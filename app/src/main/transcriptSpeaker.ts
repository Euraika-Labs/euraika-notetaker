import { ipcMain } from 'electron'
import { isId, text } from './ipcArgs'
import type { Store } from './store'

const NAME_MAX = 80

/**
 * Renames a speaker in a meeting's transcript: one line (segmentId) or every line said by `from`. `from` null or "Them"
 * means lines with no name. Returns false when nothing changed. The companion log follows from the segments trigger.
 */
export function renameTranscriptSpeaker(store: Store, meetingId: string, from: string | null, to: string, segmentId?: number): boolean {
  const name = to.trim().slice(0, NAME_MAX)
  if (!name || !store.meeting(meetingId)) return false
  const unnamed = (s: string | null) => !s?.trim()
  const same = (s: { speaker: string | null; track: string }) => (unnamed(from) || from === 'Them' ? s.track === 'them' && unnamed(s.speaker) : s.speaker === from)
  const hit = store.segments(meetingId).filter((s) => (segmentId === undefined ? same(s) : s.id === segmentId) && s.speaker !== name)
  if (!hit.length) return false
  store.setSegmentSpeakers(hit.map((s) => ({ id: s.id, speaker: name })))
  return true
}

export function hookTranscriptSpeaker(d: { store: Store; changed: (meetingId: string) => void; onSpeakers?: (meetingId: string) => void }) {
  ipcMain.handle('transcript:rename-speaker', (_e, id: unknown, from: unknown, to: unknown, segmentId?: unknown) => {
    const n = text(to, NAME_MAX * 2)
    if (!isId(id) || n === undefined || (from !== null && typeof from !== 'string')) return false
    if (segmentId !== undefined && !Number.isInteger(segmentId)) return false
    if (!renameTranscriptSpeaker(d.store, id, from, n, segmentId as number | undefined)) return false
    d.changed(id)
    d.onSpeakers?.(id)
    return true
  })
}
