import { createHash } from 'node:crypto'
import { ipcMain } from 'electron'
import type { Store } from './store'
import { parseNextSteps, type ActionItem, type ActionItemFilter } from '../shared/tasks'
import { isId, text } from './ipcArgs'

type Filter = ActionItemFilter & { done?: boolean; folderId?: string }

const itemId = (meetingId: string, t: string) => createHash('sha1').update(`${meetingId}\n${t.toLowerCase()}`).digest('hex').slice(0, 32)

/** Re-reads one meeting's notes (the enhanced ones, else the person's own) into action_items; `done` survives for items whose text is unchanged. */
export function syncMeetingTasks(store: Store, meetingId: string): void {
  const n = store.notes(meetingId)
  const items = parseNextSteps(n.enhanced?.trim() ? n.enhanced : n.mine)
  const db = store.db
  const keep = items.map((i) => itemId(meetingId, i.text))
  const now = Date.now()
  db.exec('BEGIN')
  try {
    const existing = db.prepare('SELECT id FROM action_items WHERE meeting_id = ?').all(meetingId) as { id: string }[]
    const drop = db.prepare('DELETE FROM action_items WHERE id = ?')
    for (const e of existing) if (!keep.includes(e.id)) drop.run(e.id)
    const up = db.prepare(`INSERT INTO action_items (id, meeting_id, text, owner, due, done, updated_at) VALUES (?, ?, ?, ?, ?, 0, ?)
      ON CONFLICT(id) DO UPDATE SET owner = excluded.owner, due = excluded.due`)
    items.forEach((i, k) => up.run(keep[k], meetingId, i.text, i.owner, i.due, now))
    db.exec('COMMIT')
  } catch (e) { db.exec('ROLLBACK'); throw e }
}

export function syncAllTasks(store: Store): number {
  const rows = store.db.prepare('SELECT id FROM meetings WHERE trashed_at IS NULL').all() as { id: string }[]
  for (const r of rows) syncMeetingTasks(store, r.id)
  return rows.length
}

const toItem = (r: Record<string, unknown>): ActionItem => ({
  id: String(r.id), meetingId: String(r.meeting_id), meetingTitle: String(r.title), startedAt: Number(r.started_at),
  text: String(r.text), owner: r.owner == null ? null : String(r.owner), due: r.due == null ? null : String(r.due),
  done: Number(r.done) === 1, updatedAt: Number(r.updated_at),
})
const SELECT = 'SELECT a.*, m.title, m.started_at FROM action_items a JOIN meetings m ON m.id = a.meeting_id WHERE m.trashed_at IS NULL'

export function listTasks(store: Store, f: Filter = {}): ActionItem[] {
  const where: string[] = [], args: (string | number)[] = []
  const done = f.done ?? (f.status === 'done' ? true : f.status === 'open' ? false : undefined)
  if (done !== undefined) { where.push('a.done = ?'); args.push(done ? 1 : 0) }
  if (f.owner) { where.push('a.owner = ? COLLATE NOCASE'); args.push(f.owner) }
  if (f.meetingId) { where.push('a.meeting_id = ?'); args.push(f.meetingId) }
  if (f.folderId) { where.push('a.meeting_id IN (SELECT meeting_id FROM folder_meetings WHERE folder_id = ?)'); args.push(f.folderId) }
  if (f.query) { where.push("(a.text LIKE ? ESCAPE '\\' OR a.owner LIKE ? ESCAPE '\\')"); const q = `%${f.query.replace(/[\\%_]/g, '\\$&')}%`; args.push(q, q) }
  const sql = `${SELECT}${where.map((w) => ` AND ${w}`).join('')} ORDER BY a.done, m.started_at DESC, a.rowid`
  return (store.db.prepare(sql).all(...args) as Record<string, unknown>[]).map(toItem)
}

export function toggleTask(store: Store, id: string, done: boolean): ActionItem | null {
  store.db.prepare('UPDATE action_items SET done = ?, updated_at = ? WHERE id = ?').run(done ? 1 : 0, Date.now(), id)
  const r = store.db.prepare(`${SELECT} AND a.id = ?`).get(id) as Record<string, unknown> | undefined
  return r ? toItem(r) : null
}

export function hookTasks(d: { store: Store; broadcast: (channel: string, payload?: unknown) => void }) {
  const changed = () => d.broadcast('tasks:changed')
  ipcMain.handle('tasks:list', (_e, raw?: Filter) => {
    const f: Filter = {}
    if (raw && typeof raw === 'object') {
      if (raw.status === 'all' || raw.status === 'open' || raw.status === 'done') f.status = raw.status
      if (typeof raw.done === 'boolean') f.done = raw.done
      if (raw.owner !== undefined) f.owner = text(raw.owner, 80)
      if (raw.meetingId !== undefined && isId(raw.meetingId)) f.meetingId = raw.meetingId
      if (raw.folderId !== undefined && isId(raw.folderId)) f.folderId = raw.folderId
      if (raw.query !== undefined) f.query = text(raw.query, 200)
    }
    return listTasks(d.store, f)
  })
  ipcMain.handle('tasks:toggle', (_e, id: unknown, done: unknown) => {
    if (typeof id !== 'string' || id.length > 64 || typeof done !== 'boolean') return null
    const r = toggleTask(d.store, id, done)
    changed()
    return r
  })
  ipcMain.handle('tasks:sync-all', () => { const synced = syncAllTasks(d.store); changed(); return { synced } })
}
