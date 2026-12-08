import { existsSync, readdirSync, rmSync, statSync, unlinkSync } from 'node:fs'
import { join } from 'node:path'
import type { DatabaseSync } from 'node:sqlite'
import { isId } from './ipcArgs'
import type { Store } from './store'

const DAY = 86_400_000
/** what deleteRecording.ts removes: the audio and what was worked out from it */
const AUDIO = /^(me|them)(\.joined|-clean)?\.(m4a|ogg|wav|f32)(\.joined|\.tmp|\.part)?$|^voices\.cache$/
/** a crashed recording not yet joined: may hold words the transcript lacks */
const PARTS = /^part\.\d+\.json$|^(me|them)\.\d+\.(m4a|ogg|wav)$/

const size = (p: string) => { try { return statSync(p).size } catch { return 0 } }
const treeSize = (dir: string): number => {
  let n = 0
  for (const e of readdirSync(dir, { withFileTypes: true })) n += e.isDirectory() ? treeSize(join(dir, e.name)) : size(join(dir, e.name))
  return n
}

/**
 * Deletes the audio of meetings finished more than `retentionDays` ago. Only audio goes: the row, notes and transcript
 * stay. A meeting still recording, waiting for its transcript, with neither transcript nor notes, or with unjoined parts
 * of a crashed recording keeps its audio.
 */
export function purgeExpiredRecordings(d: {
  store: Pick<Store, 'segments' | 'notes'> & { db: DatabaseSync }
  meetingsDir: string
  retentionDays: number | null | undefined
  now?: () => number
  /** a recording being written right now */
  busy?: (id: string) => boolean
}): { deletedMeetings: number; freedBytes: number } {
  const out = { deletedMeetings: 0, freedBytes: 0 }
  if (!d.retentionDays || d.retentionDays <= 0) return out
  const cutoff = (d.now ?? Date.now)() - d.retentionDays * DAY
  const rows = d.store.db.prepare("SELECT id FROM meetings WHERE state IN ('stopped', 'done') AND transcription_pending = 0 AND transcription_deferred = 0 AND transcription_state IS NULL AND ended_at IS NOT NULL AND ended_at < ?").all(cutoff)
  for (const r of rows) {
    const id = String(r.id)
    if (!isId(id) || d.busy?.(id)) continue
    const notes = d.store.notes(id)
    if (!d.store.segments(id).some((s) => s.text.trim()) && !notes.enhanced?.trim() && !notes.mine.trim()) continue
    const dir = join(d.meetingsDir, id)
    let files: string[]
    try { files = readdirSync(dir) } catch { continue }
    if (files.some((f) => PARTS.test(f))) continue
    let freed = 0
    const original = join(dir, 'original')
    if (existsSync(original)) { freed += treeSize(original); rmSync(original, { recursive: true, force: true }) }
    for (const f of files) if (AUDIO.test(f)) { freed += size(join(dir, f)); unlinkSync(join(dir, f)) }
    if (freed) { out.deletedMeetings++; out.freedBytes += freed }
  }
  return out
}

/** Bytes of audio in every meeting's folder, the database's size (with its write-ahead log), and how many meetings have a folder */
export function computeStorageUsage(d: { meetingsDir: string; dbPath: string }): { audioBytes: number; dbBytes: number; meetingCount: number } {
  let audioBytes = 0, meetingCount = 0
  const walk = (dir: string) => {
    for (const e of readdirSync(dir, { withFileTypes: true })) {
      const p = join(dir, e.name)
      if (e.isDirectory()) walk(p)
      else if (/\.(m4a|ogg|wav|f32|mp3|caf|aac|flac)$/i.test(e.name)) audioBytes += size(p)
    }
  }
  try {
    for (const e of readdirSync(d.meetingsDir, { withFileTypes: true })) if (e.isDirectory()) { meetingCount++; walk(join(d.meetingsDir, e.name)) }
  } catch { /* no meetings folder yet */ }
  return { audioBytes, dbBytes: size(d.dbPath) + size(`${d.dbPath}-wal`), meetingCount }
}
