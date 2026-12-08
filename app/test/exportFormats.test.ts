import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { mailtoUrl, toPlainTranscript, toPrintableHtml, toSrt, toVtt } from '../src/shared/exportNotes'
import { AUDIO_UPLOAD_EXTENSIONS } from '../src/shared/audioUpload'
import { openStore, type Store } from '../src/main/store'
import { createAutoExporter, exportMarkdown, keepFrontMatter, subfolderFor } from '../src/main/autoExport'
import { callAppName, decide, useCallApps } from '../src/main/detect'
import type { Meeting, Segment } from '../src/shared/types'

const at = new Date(2026, 2, 7, 9, 5).getTime()
const seg = (id: number, startMs: number, endMs: number, text: string, track: 'me' | 'them' = 'me'): Segment =>
  ({ id, meetingId: 'm', track, startMs, endMs, text, speaker: null })
const lines = [seg(1, 0, 2500, 'Hello there'), seg(2, 3_723_004, 3_725_000, 'Thanks <b>all</b>', 'them'), { ...seg(3, 5000, 6000, 'echo'), hidden: true }]
const meeting = { id: 'm', title: 'Plan <review>', startedAt: at, attendees: [{ name: 'Ann' }, { name: 'Bob' }], app: 'Zoom' } as unknown as Meeting

describe('transcript formats', () => {
  it('SRT numbers cues, uses commas in times and skips hidden lines', () => {
    const srt = toSrt(lines)
    expect(srt.startsWith('1\n00:00:00,000 --> 00:00:02,500\n')).toBe(true)
    expect(srt).toContain('2\n01:02:03,004 --> 01:02:05,000\n')
    expect(srt).not.toContain('echo')
  })
  it('VTT has its header and dots in times', () => {
    const vtt = toVtt(lines)
    expect(vtt.startsWith('WEBVTT\n\n00:00:00.000 --> 00:00:02.500\n')).toBe(true)
  })
  it('plain transcript is one line per thing said', () => {
    expect(toPlainTranscript(lines).trim().split('\n')).toHaveLength(2)
  })
})

describe('printable page and mail', () => {
  it('escapes the title and the transcript and loads nothing', () => {
    const html = toPrintableHtml(meeting, '# Notes\n\n- one', lines, false)
    expect(html).toContain('Plan &lt;review&gt;')
    expect(html).toContain('Thanks &lt;b&gt;all&lt;/b&gt;')
    expect(html).toContain("default-src 'none'")
    expect(html).not.toContain('Recorded with')
  })
  it('mailto carries the subject and a cut body', () => {
    const url = mailtoUrl(meeting, 'x'.repeat(5000))
    expect(url.startsWith('mailto:?subject=Plan%20%3Creview%3E&body=')).toBe(true)
    expect(url.length).toBeLessThan(2000)
  })
})

describe('auto export options', () => {
  const notes = { mine: 'mine', enhanced: 'summary', edited: false }
  it('rich front matter adds the properties and keeps the id first', () => {
    const md = exportMarkdown(meeting, notes, [], false, {}, { folders: ['Work'] })
    expect(md.startsWith('---\neuraika-notetaker-id: m\ntitle: "Plan <review>"\ndate: 2026-03-07\nattendees: ["Ann","Bob"]\nfolders: ["Work"]\napp: "Zoom"\n---')).toBe(true)
    expect(exportMarkdown(meeting, notes, [], false).startsWith('---\neuraika-notetaker-id: m\n---')).toBe(true)
  })
  it('keepFrontMatter keeps the person’s properties but never doubles a generated one', () => {
    const generated = '---\neuraika-notetaker-id: m\ntitle: "New"\n---\n\nbody'
    const previous = '---\neuraika-notetaker-id: m\ntitle: "Old"\nmine: yes\n---\n\nold'
    expect(keepFrontMatter(previous, generated)).toBe('---\neuraika-notetaker-id: m\ntitle: "New"\nmine: yes\n---\nbody'.replace('---\nbody', '---\n\nbody'))
  })
  it('names the subfolder by folder or month', () => {
    expect(subfolderFor('by-month', { startedAt: at }, [])).toBe('2026-03')
    expect(subfolderFor('by-folder', { startedAt: at }, ['Q1/Plans: x'])).toBe('Q1 Plans x')
    expect(subfolderFor('by-folder', { startedAt: at }, [])).toBe('')
    expect(subfolderFor('flat', { startedAt: at }, ['Work'])).toBe('')
  })

  let store: Store, root: string, home: string
  beforeEach(() => {
    vi.spyOn(console, 'error').mockImplementation(() => {})
    store = openStore(':memory:')
    root = mkdtempSync(join(tmpdir(), 'euraika-notetaker-layout-'))
    home = join(root, 'Notes'); mkdirSync(home)
  })
  afterEach(() => { vi.restoreAllMocks(); rmSync(root, { recursive: true, force: true }) })

  it('writes into a month subfolder, and into the first folder’s name', async () => {
    const m = store.createMeeting({ title: 'Sync', startedAt: at, endedAt: at + 1000, eventId: null, app: null, attendees: [], state: 'done' })
    let layout: 'by-month' | 'by-folder' = 'by-month'
    const x = createAutoExporter({ store, indexFile: join(root, 'idx.json'), folder: () => home, credit: () => false, busy: () => false, audio: async () => [],
      layout: () => layout, richFrontmatter: () => true, folders: () => ['Clients'] })
    await x.saveEarlier()
    const file = join(home, '2026-03', '2026-03-07 0905 Sync.md')
    expect(existsSync(file)).toBe(true)
    expect(readFileSync(file, 'utf8')).toContain('folders: ["Clients"]')
    layout = 'by-folder'
    await x.saveEarlier()
    // the file moves with its meeting
    expect(existsSync(join(home, 'Clients', '2026-03-07 0905 Sync.md'))).toBe(true)
    expect(existsSync(file)).toBe(false)
    expect(m.id).toBeTruthy()
  })
})

describe('audio upload extensions', () => {
  it('accepts the common audio and video containers', () => {
    for (const e of ['mp3', 'm4a', 'wav', 'ogg', 'opus', 'flac', 'webm', 'aac', 'mp4', 'mov']) expect(AUDIO_UPLOAD_EXTENSIONS).toContain(e)
  })
})

describe('more call apps', () => {
  const at0 = Date.now()
  const prompt = (bundleId: string, platform: string, title?: string) => {
    useCallApps(platform)
    return decide({ micApps: [{ bundleId, name: bundleId, title }], events: [], recording: false }, at0, new Set())
  }
  afterEach(() => useCallApps('darwin'))
  it('knows Telegram, Signal, Jitsi, RingCentral, Loom and Around on each system', () => {
    useCallApps('darwin')
    expect(callAppName('ru.keepcoder.Telegram')).toBe('Telegram')
    expect(callAppName('org.whispersystems.signal-desktop')).toBe('Signal')
    expect(callAppName('co.teamport.around')).toBe('Around')
    useCallApps('win32')
    expect(callAppName('telegram.exe')).toBe('Telegram')
    expect(callAppName('ringcentral.exe')).toBe('RingCentral')
    useCallApps('linux')
    expect(callAppName('signal-desktop')).toBe('Signal')
    expect(callAppName('jitsi-meet')).toBe('Jitsi')
    expect(callAppName('loom')).toBe('Loom')
  })
  it('a browser tab on Jitsi or Whereby counts as a call', () => {
    expect(prompt('com.google.Chrome', 'darwin', 'Standup - Jitsi Meet')?.app).toBe('Chrome')
    expect(prompt('com.google.Chrome', 'darwin', 'Whereby | Room')?.app).toBe('Chrome')
    expect(prompt('com.google.Chrome', 'darwin', 'Cat videos')).toBeNull()
  })
})
