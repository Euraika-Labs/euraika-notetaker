import { existsSync, mkdirSync, mkdtempSync, readFileSync, renameSync, rmSync, writeFileSync, type PathLike } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { afterEach, describe, expect, it, vi } from 'vitest'

vi.mock('electron', () => { const app = { getPath: (name: string) => `/fake/${name}` }; return { app, default: { app } } })
const { userDataDir, defaultUserDataDir, migrateUserDataDir, migrateDatabase, isFake } = await import('../src/main/paths')

const temporary: string[] = []
const temp = () => {
  const dir = mkdtempSync(join(tmpdir(), 'euraika-profile-'))
  temporary.push(dir)
  return dir
}

afterEach(() => {
  delete process.env.EURAIKA_NOTETAKER_USER_DATA
  delete process.env.EURAIKA_NOTETAKER_APP_DATA
  delete process.env.EURAIKA_NOTETAKER_FAKE
  while (temporary.length) rmSync(temporary.pop()!, { recursive: true, force: true })
})

describe('userDataDir', () => {
  it('is the separate profile when one is set (tests)', () => {
    process.env.EURAIKA_NOTETAKER_USER_DATA = '/tmp/profile'
    expect(userDataDir()).toBe('/tmp/profile')
    expect(migrateUserDataDir().path).toBe('/tmp/profile')
  })
  it('uses the Euraika-Notetaker folder in app data for a new installation', () => {
    expect(userDataDir()).toBe(join('/fake/appData', 'Euraika-Notetaker'))
  })
  it('still finds an existing Yogurt profile before it is renamed', () => {
    const dir = temp()
    mkdirSync(join(dir, 'Yogurt'))
    expect(defaultUserDataDir(dir)).toBe(join(dir, 'Yogurt'))
  })
})

describe('profile migration', () => {
  it('renames an existing Yogurt profile with every file inside it', () => {
    const dir = temp(), legacy = join(dir, 'Yogurt'), current = join(dir, 'Euraika-Notetaker')
    mkdirSync(legacy)
    writeFileSync(join(legacy, 'settings.json'), '{"meetings":"kept"}')
    const result = migrateUserDataDir(dir)
    expect(result).toEqual({ path: current, migrated: true })
    expect(readFileSync(join(current, 'settings.json'), 'utf8')).toBe('{"meetings":"kept"}')
    expect(existsSync(legacy)).toBe(false)
    expect(defaultUserDataDir(dir)).toBe(current)
  })
  it('uses the new profile on a fresh installation without creating it early', () => {
    const dir = temp(), current = join(dir, 'Euraika-Notetaker')
    expect(migrateUserDataDir(dir)).toEqual({ path: current, migrated: false })
    expect(existsSync(current)).toBe(false)
  })
  it('never merges or deletes either profile when both already exist', () => {
    const dir = temp(), legacy = join(dir, 'Yogurt'), current = join(dir, 'Euraika-Notetaker')
    mkdirSync(legacy); mkdirSync(current)
    writeFileSync(join(legacy, 'old.txt'), 'old')
    writeFileSync(join(current, 'new.txt'), 'new')
    expect(migrateUserDataDir(dir)).toEqual({ path: current, migrated: false })
    expect(readFileSync(join(legacy, 'old.txt'), 'utf8')).toBe('old')
    expect(readFileSync(join(current, 'new.txt'), 'utf8')).toBe('new')
  })
  it('keeps using the old profile when renaming fails', () => {
    const dir = temp(), legacy = join(dir, 'Yogurt')
    mkdirSync(legacy)
    writeFileSync(join(legacy, 'settings.json'), 'kept')
    const result = migrateUserDataDir(dir, () => { throw new Error('profile is locked') })
    expect(result.path).toBe(legacy)
    expect(result.migrated).toBe(false)
    expect(result.error).toBeInstanceOf(Error)
    expect(readFileSync(join(legacy, 'settings.json'), 'utf8')).toBe('kept')
    expect(existsSync(join(dir, 'Euraika-Notetaker'))).toBe(false)
  })
  it('never renames an explicitly selected development or test profile', () => {
    const dir = temp(), legacy = join(dir, 'Yogurt')
    mkdirSync(legacy)
    process.env.EURAIKA_NOTETAKER_USER_DATA = join(dir, 'separate')
    expect(migrateUserDataDir(dir)).toEqual({ path: join(dir, 'separate'), migrated: false })
    expect(existsSync(legacy)).toBe(true)
  })
})

describe('database migration', () => {
  it('renames an existing database with its write-ahead files', () => {
    const dir = temp()
    for (const suffix of ['', '-wal', '-shm']) writeFileSync(join(dir, `yogurt.db${suffix}`), suffix || 'db')
    expect(migrateDatabase(dir)).toBe(join(dir, 'euraika-notetaker.db'))
    for (const suffix of ['', '-wal', '-shm']) {
      expect(readFileSync(join(dir, `euraika-notetaker.db${suffix}`), 'utf8')).toBe(suffix || 'db')
      expect(existsSync(join(dir, `yogurt.db${suffix}`))).toBe(false)
    }
  })
  it('keeps the old database, whole, when renaming one of its files fails', () => {
    const dir = temp()
    writeFileSync(join(dir, 'yogurt.db'), 'db'); writeFileSync(join(dir, 'yogurt.db-wal'), 'wal')
    const rename = (from: PathLike, to: PathLike) => {
      if (String(from).endsWith('-wal')) throw new Error('the database is locked')
      renameSync(from, to)
    }
    expect(migrateDatabase(dir, rename)).toBe(join(dir, 'yogurt.db'))
    expect(readFileSync(join(dir, 'yogurt.db'), 'utf8')).toBe('db')
    expect(readFileSync(join(dir, 'yogurt.db-wal'), 'utf8')).toBe('wal')
    expect(existsSync(join(dir, 'euraika-notetaker.db'))).toBe(false)
  })
  it('leaves both alone when a database under the new name already exists', () => {
    const dir = temp()
    writeFileSync(join(dir, 'yogurt.db'), 'old'); writeFileSync(join(dir, 'euraika-notetaker.db'), 'new')
    expect(migrateDatabase(dir)).toBe(join(dir, 'euraika-notetaker.db'))
    expect(readFileSync(join(dir, 'yogurt.db'), 'utf8')).toBe('old')
  })
})

describe('isFake', () => {
  it('is on only with EURAIKA_NOTETAKER_FAKE=1', () => {
    expect(isFake()).toBe(false)
    process.env.EURAIKA_NOTETAKER_FAKE = '1'
    expect(isFake()).toBe(true)
  })
})
