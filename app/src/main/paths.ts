// a default import, so plain Node (local recording checks) can load this file too
import electron from 'electron'
import { existsSync, readFileSync, renameSync } from 'node:fs'
import { isAbsolute, join } from 'node:path'
import { LEGACY_PROFILE_NAME, PROFILE_NAME } from '../shared/brand'

function profilePaths(appData: string): { current: string; legacy: string } {
  return { current: join(appData, PROFILE_NAME), legacy: join(appData, LEGACY_PROFILE_NAME) }
}

/** New installs use Euraika-Notetaker. Before migration, helpers still find an existing Yogurt profile. */
export function defaultUserDataDir(appData: string): string {
  const { current, legacy } = profilePaths(appData)
  return existsSync(current) || !existsSync(legacy) ? current : legacy
}

function appDataDir(): string {
  // Lets startup tests migrate a disposable profile without changing the whole HOME seen by Chromium.
  return process.env.EURAIKA_NOTETAKER_APP_DATA ?? electron.app.getPath('appData')
}

export const userDataDir = (): string => process.env.EURAIKA_NOTETAKER_USER_DATA ?? defaultUserDataDir(appDataDir())

export type ProfileMigration = { path: string; migrated: boolean; error?: unknown }

/** Rename the whole profile in place, never merge or delete it. A failed rename keeps using the old profile. */
export function migrateUserDataDir(appData = appDataDir(), rename: typeof renameSync = renameSync): ProfileMigration {
  if (process.env.EURAIKA_NOTETAKER_USER_DATA) return { path: process.env.EURAIKA_NOTETAKER_USER_DATA, migrated: false }
  const { current, legacy } = profilePaths(appData)
  if (existsSync(current) || !existsSync(legacy)) return { path: current, migrated: false }
  try {
    rename(legacy, current)
    return { path: current, migrated: true }
  } catch (error) {
    return { path: legacy, migrated: false, error }
  }
}

export const DATABASE_FILE = 'euraika-notetaker.db'

/** The database's name changed with the app's. An existing one is renamed once, with its write-ahead files. */
export function migrateDatabase(dir: string, rename: typeof renameSync = renameSync): string {
  const current = join(dir, DATABASE_FILE), legacy = join(dir, 'yogurt.db')
  if (existsSync(current) || !existsSync(legacy)) return current
  const renamed: string[] = []
  try {
    for (const suffix of ['', '-wal', '-shm']) {
      if (!existsSync(legacy + suffix)) continue
      rename(legacy + suffix, current + suffix)
      renamed.push(suffix)
    }
    return current
  } catch (error) {
    // all of it or none: a database without its write-ahead file opens without the latest meetings
    for (const suffix of renamed.reverse()) try { rename(current + suffix, legacy + suffix) } catch { /* reported next */ }
    console.warn('could not rename the database, keeping', legacy, error)
    return legacy
  }
}

/**
 * Where the downloaded models live (5 to 12 GB): EURAIKA_NOTETAKER_MODELS_DIR, else the folder the Windows installer asked for
 * (build/installer.nsh writes it to models-dir.txt, UTF-16 with a byte-order mark), else <profile>/models.
 * Settings, meetings and logs stay in the profile either way.
 */
export const modelsFolder = (): string => {
  const env = process.env.EURAIKA_NOTETAKER_MODELS_DIR
  if (env && isAbsolute(env)) return env
  try {
    const raw = readFileSync(join(userDataDir(), 'models-dir.txt'))
    const text = raw[0] === 0xff && raw[1] === 0xfe ? raw.subarray(2).toString('utf16le') : raw.toString('utf8')
    const chosen = text.trim()
    if (chosen && isAbsolute(chosen)) return chosen
  } catch { /* no folder chosen */ }
  return join(userDataDir(), 'models')
}

/** Test mode: stand-ins for everything that needs a model, the microphone or a calendar */
export const isFake = (): boolean => process.env.EURAIKA_NOTETAKER_FAKE === '1'
