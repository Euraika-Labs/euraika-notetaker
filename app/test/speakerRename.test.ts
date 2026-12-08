import { afterEach, describe, expect, it, vi } from 'vitest'
import { mkdtempSync, rmSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { openStore, type Store } from '../src/main/store'
import { renameTranscriptSpeaker } from '../src/main/transcriptSpeaker'

vi.mock('electron', () => ({ ipcMain: { handle: vi.fn() } }))

const dirs: string[] = []
const stores: Store[] = []
afterEach(() => {
  stores.splice(0).forEach((s) => s.close())
  dirs.splice(0).forEach((d) => rmSync(d, { recursive: true, force: true }))
})

function setup() {
  const d = mkdtempSync(join(tmpdir(), 'euraika-notetaker-speaker-'))
  dirs.push(d)
  const s = openStore(join(d, 'euraika-notetaker.db'))
  stores.push(s)
  const m = s.createMeeting({ title: 'M', startedAt: 1, endedAt: null, eventId: null, app: null, attendees: [], state: 'done' })
  const seg = (track: 'me' | 'them', startMs: number, speaker: string | null) => ({ meetingId: m.id, track, startMs, endMs: startMs + 500, text: `l${startMs}`, speaker })
  s.addSegments([seg('me', 0, null), seg('them', 1000, 'Speaker 1'), seg('them', 2000, 'Speaker 1'), seg('them', 3000, 'Speaker 2'), seg('them', 4000, null)])
  return { s, id: m.id }
}
const speakers = (s: Store, id: string) => s.segments(id).map((x) => x.speaker)
const lastSeq = (s: Store) => Number((s.db.prepare('SELECT MAX(seq) AS m FROM companion_changes').get() as { m: number }).m)

describe('renameTranscriptSpeaker', () => {
  it('renames every line of a speaker', () => {
    const { s, id } = setup()
    expect(renameTranscriptSpeaker(s, id, 'Speaker 1', ' Ada ')).toBe(true)
    expect(speakers(s, id)).toEqual([null, 'Ada', 'Ada', 'Speaker 2', null])
  })
  it('renames one line only when given its id', () => {
    const { s, id } = setup()
    const second = s.segments(id)[1]
    expect(renameTranscriptSpeaker(s, id, 'Speaker 1', 'Ada', second.id)).toBe(true)
    expect(speakers(s, id)).toEqual([null, 'Ada', 'Speaker 1', 'Speaker 2', null])
  })
  it('renames "Them" (no name) on the other side only, never the mic', () => {
    const { s, id } = setup()
    expect(renameTranscriptSpeaker(s, id, 'Them', 'Bob')).toBe(true)
    expect(speakers(s, id)).toEqual([null, 'Speaker 1', 'Speaker 1', 'Speaker 2', 'Bob'])
  })
  it('does nothing for blank names, unknown meetings or no match, and logs a change for the phone', () => {
    const { s, id } = setup()
    expect(renameTranscriptSpeaker(s, id, 'Speaker 1', '  ')).toBe(false)
    expect(renameTranscriptSpeaker(s, 'missing', 'Speaker 1', 'Ada')).toBe(false)
    expect(renameTranscriptSpeaker(s, id, 'Nobody', 'Ada')).toBe(false)
    const before = lastSeq(s)
    renameTranscriptSpeaker(s, id, 'Speaker 2', 'Cy')
    expect(lastSeq(s)).toBeGreaterThan(before)
  })
})
