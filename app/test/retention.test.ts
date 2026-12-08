import { afterEach, beforeEach, describe, expect, it } from 'vitest'
import { existsSync, mkdirSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { openStore, type Store } from '../src/main/store'
import { computeStorageUsage, purgeExpiredRecordings } from '../src/main/retention'

const DAY = 86_400_000

describe('retention', () => {
  let root: string, dir: string, store: Store
  const now = Date.UTC(2026, 5, 1)
  beforeEach(() => {
    root = mkdtempSync(join(tmpdir(), 'euraika-notetaker-retention-'))
    dir = join(root, 'meetings')
    store = openStore(join(root, 'db.sqlite'))
  })
  afterEach(() => { store.db.close(); rmSync(root, { recursive: true, force: true }) })

  const meeting = (o: { ageDays: number; state?: 'recording' | 'done' | 'stopped'; text?: boolean }) => {
    const m = store.createMeeting({ title: 'm', startedAt: now - o.ageDays * DAY, endedAt: o.state === 'recording' ? null : now - o.ageDays * DAY + 1000, eventId: null, app: null, attendees: [], state: o.state ?? 'done' })
    if (o.text !== false) store.addSegments([{ meetingId: m.id, track: 'me', startMs: 0, endMs: 1, text: 'hi', speaker: null }])
    mkdirSync(join(dir, m.id), { recursive: true })
    writeFileSync(join(dir, m.id, 'me.m4a'), Buffer.alloc(100))
    writeFileSync(join(dir, m.id, 'them.m4a'), Buffer.alloc(50))
    return m.id
  }
  const run = (retentionDays: number | null = 30) => purgeExpiredRecordings({ store, meetingsDir: dir, retentionDays, now: () => now })

  it('deletes only the audio of old, transcribed meetings', () => {
    const old = meeting({ ageDays: 60 }), recent = meeting({ ageDays: 5 })
    expect(run()).toEqual({ deletedMeetings: 1, freedBytes: 150 })
    expect(existsSync(join(dir, old, 'me.m4a'))).toBe(false)
    expect(existsSync(join(dir, recent, 'me.m4a'))).toBe(true)
    expect(store.meeting(old)).toBeTruthy()
    expect(store.segments(old)).toHaveLength(1)
  })

  it('keeps active recordings, untranscribed or deferred meetings, unjoined parts, and everything when off', () => {
    const active = meeting({ ageDays: 60, state: 'recording' })
    const empty = meeting({ ageDays: 60, text: false })
    const parts = meeting({ ageDays: 60 })
    writeFileSync(join(dir, parts, 'me.1.m4a'), 'x')
    const deferred = meeting({ ageDays: 60 })
    store.db.prepare('UPDATE meetings SET transcription_deferred = 1 WHERE id = ?').run(deferred)
    const transcribing = meeting({ ageDays: 60 })
    store.db.prepare("UPDATE meetings SET transcription_state = 'transcribing' WHERE id = ?").run(transcribing)
    expect(run()).toEqual({ deletedMeetings: 0, freedBytes: 0 })
    for (const id of [active, empty, parts, deferred, transcribing]) expect(existsSync(join(dir, id, 'me.m4a'))).toBe(true)
    const old = meeting({ ageDays: 60 })
    expect(run(null).deletedMeetings).toBe(0)
    expect(existsSync(join(dir, old, 'me.m4a'))).toBe(true)
  })

  it('does not count a meeting waiting on notes only as safe when it has none', () => {
    const id = meeting({ ageDays: 60, text: false })
    store.setNotes(id, { mine: 'my notes' })
    expect(run().deletedMeetings).toBe(1)
  })

  it('computes storage usage', () => {
    meeting({ ageDays: 1 }); meeting({ ageDays: 2 })
    const u = computeStorageUsage({ meetingsDir: dir, dbPath: join(root, 'db.sqlite') })
    expect(u.audioBytes).toBe(300)
    expect(u.meetingCount).toBe(2)
    expect(u.dbBytes).toBeGreaterThan(0)
    expect(computeStorageUsage({ meetingsDir: join(root, 'none'), dbPath: join(root, 'none.db') })).toEqual({ audioBytes: 0, dbBytes: 0, meetingCount: 0 })
  })
})
