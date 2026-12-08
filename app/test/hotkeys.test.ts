import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { mkdtempSync, rmSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { openStore, type Store } from '../src/main/store'

const handlers = new Map<string, (...args: unknown[]) => unknown>()
vi.mock('electron', () => ({ ipcMain: { handle: (c: string, h: (...a: unknown[]) => unknown) => handlers.set(c, h) } }))
import { createHotkeyManager, hookHotkeys } from '../src/main/hotkeys'
import { acceleratorOf } from '../src/renderer/src/components/HotkeySettings'

let dir: string, store: Store, file: string
beforeEach(() => {
  handlers.clear(); delete process.env.EURAIKA_NOTETAKER_FAKE
  dir = mkdtempSync(join(tmpdir(), 'euraika-notetaker-hotkeys-')); file = join(dir, 'settings.json'); store = openStore(join(dir, 'euraika-notetaker.db'))
})
afterEach(() => { store.close(); rmSync(dir, { recursive: true, force: true }) })

const shortcuts = (taken: string[] = []) => {
  const live = new Map<string, () => void>()
  return { live, register: vi.fn((a: string, cb: () => void) => { if (taken.includes(a)) return false; live.set(a, cb); return true }), unregister: vi.fn((a: string) => { live.delete(a) }) }
}
const actions = () => ({ toggleRecording: vi.fn(), togglePause: vi.fn(), toggleMute: vi.fn(), bookmark: vi.fn() })

describe('hotkeys', () => {
  it('registers, reports failures and replaces earlier registrations', () => {
    const g = shortcuts(['Ctrl+Y']), a = actions()
    const m = createHotkeyManager({ globalShortcut: g, settingsFile: file, actions: a })
    const r = m.apply({ toggleRecording: 'Ctrl+R', bookmark: 'Ctrl+Y', togglePause: 'Ctrl+R' })
    expect(r.failed.sort()).toEqual(['bookmark', 'togglePause'])
    g.live.get('Ctrl+R')!()
    expect(a.toggleRecording).toHaveBeenCalled()
    m.apply({})
    expect(g.live.size).toBe(0)
  })
  it('does nothing in fake mode and survives a throwing register', () => {
    process.env.EURAIKA_NOTETAKER_FAKE = '1'
    const g = shortcuts()
    createHotkeyManager({ globalShortcut: g, settingsFile: file, actions: actions() }).apply({ toggleMute: 'Ctrl+M' })
    expect(g.register).not.toHaveBeenCalled()
    delete process.env.EURAIKA_NOTETAKER_FAKE
    const bad = { register: () => { throw new Error('no') }, unregister: () => {} }
    expect(createHotkeyManager({ globalShortcut: bad, settingsFile: file, actions: actions() }).apply({ toggleMute: 'x' }).failed).toEqual(['toggleMute'])
  })
  it('saves the config and stores bookmarks at the recording position', () => {
    const m = store.createMeeting({ title: 'A', startedAt: 1, endedAt: null, eventId: null, app: null, attendees: [], state: 'recording' })
    const manager = createHotkeyManager({ globalShortcut: shortcuts(), settingsFile: file, actions: actions() })
    hookHotkeys({ manager, store, settingsFile: file, activeMeeting: () => m.id, recordingElapsedMs: () => 12_345 })
    expect(handlers.get('hotkeys:set')!({}, { bookmark: 'Ctrl+B', bogus: 'x' })).toMatchObject({ ok: true, config: { bookmark: 'Ctrl+B' } })
    expect(handlers.get('hotkeys:get')!({})).toEqual({ bookmark: 'Ctrl+B' })
    handlers.get('hotkeys:add-bookmark')!({}, m.id, 'Pricing')
    handlers.get('hotkeys:add-bookmark')!({}, m.id)
    expect(handlers.get('hotkeys:add-bookmark')!({}, 'nope')).toBeNull()
    const list = handlers.get('hotkeys:bookmarks')!({}, m.id) as { label: string; atMs: number }[]
    expect(list.map((b) => [b.label, b.atMs]).sort()).toEqual([['Bookmark 2', 12_345], ['Pricing', 12_345]])
  })
  it('builds accelerators from key presses and refuses bare keys', () => {
    const k = { key: 'b', metaKey: true, ctrlKey: false, altKey: false, shiftKey: true }
    expect(acceleratorOf(k)).toBe('CommandOrControl+Shift+B')
    expect(acceleratorOf({ ...k, metaKey: false, shiftKey: false })).toBeUndefined()
    expect(acceleratorOf({ ...k, key: 'Shift' })).toBeUndefined()
  })
})
