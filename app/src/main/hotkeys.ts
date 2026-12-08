import { randomUUID } from 'node:crypto'
import { ipcMain } from 'electron'
import type { Store } from './store'
import { isFake } from './paths'
import { loadSettings, updateSettings } from './settings'
import { HOTKEY_ACTIONS, type HotkeyAction, type HotkeysConfig, type MeetingBookmark } from '../shared/hotkeys'
import { isId, text } from './ipcArgs'

type Shortcuts = { register(accelerator: string, cb: () => void): boolean; unregister(accelerator: string): void }
export type HotkeyManager = { apply(cfg: HotkeysConfig): { ok: boolean; config: HotkeysConfig; failed: string[] }; dispose(): void }

/** Registers each configured accelerator once; one that cannot be registered (taken by another app, malformed) is reported, never thrown. */
export function createHotkeyManager(d: { globalShortcut: Shortcuts; settingsFile: string; actions: Record<HotkeyAction, () => void> }): HotkeyManager {
  let registered: string[] = []
  const clear = () => { for (const a of registered) { try { d.globalShortcut.unregister(a) } catch { /* already gone */ } } registered = [] }
  const apply: HotkeyManager['apply'] = (cfg) => {
    clear()
    const config: HotkeysConfig = {}
    const failed: string[] = []
    const used = new Set<string>()
    for (const action of HOTKEY_ACTIONS) {
      const accel = cfg[action]?.trim()
      if (!accel) continue
      config[action] = accel
      if (isFake()) continue
      let ok = false
      // the same accelerator on two actions: the first one wins
      if (!used.has(accel.toLowerCase())) {
        try { ok = d.globalShortcut.register(accel, () => { try { d.actions[action]() } catch { /* an action must never crash main */ } }) } catch { ok = false }
      }
      if (ok) { registered.push(accel); used.add(accel.toLowerCase()) } else failed.push(action)
    }
    return { ok: !failed.length, config, failed }
  }
  apply(loadSettings(d.settingsFile).hotkeys ?? {})
  return { apply, dispose: clear }
}

const toBookmark = (r: Record<string, unknown>): MeetingBookmark => ({
  id: String(r.id), meetingId: String(r.meeting_id), atMs: Number(r.at_ms), label: String(r.label), createdAt: Number(r.created_at),
})

export function listBookmarks(store: Store, meetingId: string): MeetingBookmark[] {
  return (store.db.prepare('SELECT * FROM meeting_bookmarks WHERE meeting_id = ? ORDER BY at_ms, created_at').all(meetingId) as Record<string, unknown>[]).map(toBookmark)
}

/** atMs: how far into the recording; a meeting that is not recording gets 0 */
export function addBookmark(store: Store, meetingId: string, atMs: number, label?: string): MeetingBookmark | null {
  if (!store.meeting(meetingId)) return null
  const at = Math.max(0, Math.round(atMs))
  const n = (store.db.prepare('SELECT count(*) AS n FROM meeting_bookmarks WHERE meeting_id = ?').get(meetingId) as { n: number }).n
  const b: MeetingBookmark = { id: randomUUID(), meetingId, atMs: at, label: label?.trim() || `Bookmark ${n + 1}`, createdAt: Date.now() }
  store.db.prepare('INSERT INTO meeting_bookmarks (id, meeting_id, at_ms, label, created_at) VALUES (?, ?, ?, ?, ?)').run(b.id, b.meetingId, b.atMs, b.label, b.createdAt)
  return b
}

export function hookHotkeys(d: { manager: HotkeyManager; store: Store; settingsFile: string; activeMeeting: () => string | undefined; recordingElapsedMs: () => number }) {
  ipcMain.handle('hotkeys:get', () => loadSettings(d.settingsFile).hotkeys ?? {})
  ipcMain.handle('hotkeys:set', (_e, raw: unknown) => {
    const cfg: HotkeysConfig = {}
    if (raw && typeof raw === 'object') for (const a of HOTKEY_ACTIONS) { const v = text((raw as Record<string, unknown>)[a], 80)?.trim(); if (v) cfg[a] = v }
    const r = d.manager.apply(cfg)
    updateSettings(d.settingsFile, { hotkeys: r.config })
    return r
  })
  ipcMain.handle('hotkeys:bookmarks', (_e, id: unknown) => (isId(id) ? listBookmarks(d.store, id) : []))
  ipcMain.handle('hotkeys:add-bookmark', (_e, id: unknown, label: unknown) => {
    if (!isId(id)) return null
    return addBookmark(d.store, id, id === d.activeMeeting() ? d.recordingElapsedMs() : 0, text(label, 120))
  })
}
