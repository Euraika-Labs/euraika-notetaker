import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { mkdtempSync, rmSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { openStore, type Store } from '../src/main/store'

const handlers = new Map<string, (...args: unknown[]) => unknown>()
vi.mock('electron', () => ({ ipcMain: { handle: (c: string, h: (...a: unknown[]) => unknown) => handlers.set(c, h) } }))
import { hookTasks, listTasks, syncAllTasks, syncMeetingTasks, toggleTask } from '../src/main/tasks'

let dir: string, store: Store
const mk = (title: string, enhanced: string | null, mine = '') => {
  const m = store.createMeeting({ title, startedAt: Date.now(), endedAt: null, eventId: null, app: null, attendees: [], state: 'done' })
  store.setNotes(m.id, { mine, enhanced })
  return m.id
}
beforeEach(() => { handlers.clear(); dir = mkdtempSync(join(tmpdir(), 'euraika-notetaker-tasks-')); store = openStore(join(dir, 'euraika-notetaker.db')) })
afterEach(() => { store.close(); rmSync(dir, { recursive: true, force: true }) })

describe('tasks', () => {
  it('extracts items, falls back to own notes and keeps done across re-syncs', () => {
    const a = mk('A', '## Next steps\n- Alice: send the deck (by Friday)\n- book a room')
    const b = mk('B', null, '- [ ] call Bob')
    syncAllTasks(store)
    const all = listTasks(store)
    expect(all.map((i) => i.text).sort()).toEqual(['book a room', 'call Bob', 'send the deck'])
    const deck = all.find((i) => i.text === 'send the deck')!
    expect(deck).toMatchObject({ owner: 'Alice', due: 'Friday', meetingId: a })
    toggleTask(store, deck.id, true)
    store.setNotes(a, { enhanced: '## Next steps\n- Alice: send the deck (by Monday)\n- new thing' })
    syncMeetingTasks(store, a)
    const now = listTasks(store, { meetingId: a })
    expect(now.map((i) => [i.text, i.done, i.due]).sort()).toEqual([['new thing', false, null], ['send the deck', true, 'Monday']])
    expect(listTasks(store, { done: false }).some((i) => i.meetingId === b)).toBe(true)
    expect(listTasks(store, { status: 'done' })).toHaveLength(1)
    expect(listTasks(store, { owner: 'alice' })).toHaveLength(1)
  })
  it('hides tasks of trashed meetings and filters by folder', () => {
    const a = mk('A', '- [ ] one'), b = mk('B', '- [ ] two')
    syncAllTasks(store)
    const f = store.createFolder('F'); store.addToFolder(f.id, b)
    expect(listTasks(store, { folderId: f.id }).map((i) => i.text)).toEqual(['two'])
    store.trashMeeting(a)
    expect(listTasks(store).map((i) => i.text)).toEqual(['two'])
  })
  it('serves IPC and broadcasts changes', () => {
    const broadcast = vi.fn()
    hookTasks({ store, broadcast })
    mk('A', '- [ ] one')
    expect(handlers.get('tasks:sync-all')!({})).toEqual({ synced: 1 })
    const [item] = handlers.get('tasks:list')!({}, { status: 'open' }) as { id: string }[]
    expect(handlers.get('tasks:toggle')!({}, item.id, true)).toMatchObject({ done: true })
    expect(handlers.get('tasks:toggle')!({}, 5, true)).toBeNull()
    expect(broadcast).toHaveBeenCalledWith('tasks:changed')
  })
})
