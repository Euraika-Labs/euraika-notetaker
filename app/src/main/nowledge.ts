import { createHash, randomUUID } from 'node:crypto'
import { readFileSync, renameSync, writeFileSync } from 'node:fs'
import type { DatabaseSync } from 'node:sqlite'
import { toMarkdownFile, whoSaid } from '../shared/exportNotes'
import { joinSaid } from '../shared/said'
import { clock, turns } from '../shared/transcript'
import { Debounce } from './autoExport'
import type { Meeting, Notes, Segment, Store } from './store'

/**
 * Each finished meeting kept in Nowledge Mem, the person's own knowledge app: the transcript as a thread, the notes as a
 * memory linked to it. One way only, read from the same change log as auto export (autoExport.ts), so every write path
 * counts. Each folder is a Space of the same name, made when first needed; a meeting in no folder goes to the Space the
 * person picked (Default unless they did), one in several to the folder it joined first, and it moves along when that changes. Off unless turned on; it only talks to the
 * Nowledge server the person's own Nowledge Mem app is set up for.
 */

export const SOURCE = 'euraika-notetaker'
export const threadId = (meetingId: string) => `${SOURCE}-${meetingId}`
export const notesId = (meetingId: string) => `${SOURCE}-${meetingId}-notes`

export type NowledgeTarget = { url: string; key?: string }
/** Nowledge Mem's own client config (nmem and the app write it); the local server when there is none */
export function nowledgeTarget(configFile: string): NowledgeTarget {
  try {
    const c = JSON.parse(readFileSync(configFile, 'utf8'))
    if (typeof c.apiUrl === 'string' && /^https?:\/\//.test(c.apiUrl)) return { url: c.apiUrl.replace(/\/+$/, ''), key: typeof c.apiKey === 'string' && c.apiKey ? c.apiKey : undefined }
  } catch { /* no config: the app on this computer */ }
  return { url: 'http://127.0.0.1:14242' }
}

/** One message per turn, with the speaker's name up front: Nowledge shows and searches the text, metadata keeps who and when */
export function threadPayload(m: Meeting, segments: Segment[]) {
  const messages = turns(segments).map((turn) => {
    const speaker = whoSaid(turn[0]), start = turn[0].startMs
    return { role: 'user', content: `**${speaker}** (${clock(start)}): ${joinSaid(turn.map((l) => l.text))}`,
      timestamp: new Date(m.startedAt + start).toISOString(),
      metadata: { speaker, track: turn[0].track, start_ms: start, end_ms: turn[turn.length - 1].endMs } }
  })
  return { thread_id: threadId(m.id), title: m.title, source: SOURCE, messages,
    participants: m.attendees.map((a) => a.name.trim()).filter(Boolean),
    metadata: { meeting_id: m.id, started_at: new Date(m.startedAt).toISOString(), ...(m.endedAt ? { ended_at: new Date(m.endedAt).toISOString() } : {}), ...(m.app ? { app: m.app } : {}) } }
}

const day = (at: number) => { const d = new Date(at); return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}` }

/** The summary (or the person's notes when there is none) and their own notes, as auto export writes them; null when both are empty */
export function notesPayload(m: Meeting, notes: Notes, withThread: boolean) {
  const summary = notes.enhanced != null
  if (!(summary ? notes.enhanced! : notes.mine).trim() && !notes.mine.trim()) return null
  return { id: notesId(m.id), title: m.title, source: SOURCE, labels: ['meeting'], event_start: day(m.startedAt),
    content: toMarkdownFile(m, summary ? notes.enhanced! : notes.mine, [], false, summary ? notes.mine : '').trim(),
    ...(withThread ? { source_thread_id: threadId(m.id) } : {}) }
}

type Fetch = (url: string, init: { method: string; headers: Record<string, string>; body?: string }) => Promise<{ ok: boolean; status: number; json(): Promise<unknown> }>
/** hashes of what was sent, and where: the folder's name ('' for none) and the Space it was sent to; titled: the title made the thread's own */
type Entry = { thread?: string; notes?: string; folder?: string; space?: string; titled?: string }
type Index = { cursor: number; meetings: Record<string, Entry> }
export type NowledgeStatus = { failed: boolean }

const ENTITIES = new Set(['meeting', 'notes', 'segments'])
const FOLDERS = new Set(['folder', 'folderMembers'])
const DEFAULT_SPACE = 'default'
type Space = { id: string; name: string; aliases?: string[] }
const hash = (v: unknown) => createHash('sha256').update(JSON.stringify(v)).digest('hex')

export function createNowledgeSync(d: {
  store: Pick<Store, 'meeting' | 'notes' | 'segments'> & { db: DatabaseSync }
  /** in app data */
  indexFile: string
  on: () => boolean
  target: () => NowledgeTarget
  /** its notes are being written: wait for them */
  busy: (id: string) => boolean
  /** the Space's name for meetings in no folder; '' for Default */
  homeSpace?: () => string
  fetch: Fetch
  now?: () => number
  quietMs?: number
  maxWaitMs?: number
  /** a server that failed is tried again after this long */
  retryMs?: number
  status?: (s: NowledgeStatus) => void
}) {
  const now = d.now ?? Date.now
  const debounce = new Debounce(d.quietMs ?? 4000, d.maxWaitMs ?? 60_000)
  const waiting = new Set<string>()
  const retry = new Set<string>()
  let failed = false, failedAt = 0, titlesChecked = false
  let running: Promise<unknown> = Promise.resolve()

  const load = (): Index => {
    try {
      const j = JSON.parse(readFileSync(d.indexFile, 'utf8'))
      return { cursor: Number(j.cursor) || 0, meetings: j.meetings && typeof j.meetings === 'object' ? j.meetings : {} }
    } catch { return { cursor: 0, meetings: {} } }
  }
  let index = load()
  const save = () => {
    const tmp = `${d.indexFile}.${randomUUID()}.tmp`
    writeFileSync(tmp, JSON.stringify(index))
    renameSync(tmp, d.indexFile)
  }
  const head = () => Number(d.store.db.prepare('SELECT COALESCE(MAX(seq), 0) AS seq FROM companion_changes').get()?.seq ?? 0)
  const setFailed = (on: boolean, err?: unknown) => {
    if (on) failedAt = now()
    if (on && !failed) console.error('nowledge: could not reach Nowledge Mem', err)
    if (on !== failed) { failed = on; d.status?.({ failed }) }
  }

  /** the folder a meeting is filed under: the one it joined first; '' for none */
  const folderOf = (id: string): string => String(d.store.db.prepare(
    'SELECT f.name FROM folder_meetings fm JOIN folders f ON f.id = fm.folder_id WHERE fm.meeting_id = ? ORDER BY fm.added_at, f.name LIMIT 1').get(id)?.name ?? '').trim()

  /** Space ids by lowercased name and alias, read again when a name isn't there */
  let spaces = new Map<string, string>()
  const learn = (list: unknown) => {
    for (const sp of (list as { spaces?: Space[] })?.spaces ?? []) for (const n of [sp.name, ...(sp.aliases ?? [])]) spaces.set(n.toLowerCase(), sp.id)
  }
  async function spaceFor(folder: string): Promise<string> {
    const name = folder || (d.homeSpace?.() ?? '').trim()
    if (!name) return DEFAULT_SPACE
    const key = name.toLowerCase()
    if (!spaces.has(key)) { spaces = new Map(); learn(await call('GET', '/spaces')) }
    if (!spaces.has(key)) learn(await call('POST', '/spaces', { name }))
    const id = spaces.get(key)
    if (!id) throw new Error('no space for a folder')
    return id
  }

  /** Nowledge retitles threads in its automatic review unless the title is a manual one (nmem_manual_title), set through
   *  POST /threads/{id}/title. That route is off unless the server sets NMEM_THREAD_TITLE_UPDATE_ENABLED=1: then threads
   *  keep the title they were imported with only until the review. false: refused here, not tried again this run */
  let titlesAllowed = true
  async function ownTitle(threadId: string, space: string, title: string): Promise<boolean> {
    if (!titlesAllowed) return false
    const path = `/threads/${encodeURIComponent(threadId)}`
    try {
      const d = await call('GET', `${path}?space_id=${encodeURIComponent(space)}`) as { thread?: { id?: string; title?: string; metadata?: { nmem_manual_title?: boolean } } }
      const t = d.thread
      if (!t?.id) return false
      if (t.title === title && t.metadata?.nmem_manual_title === true) return true
      const put = (value: string) => call('POST', `${path}/title`, { space_id: space, expected_storage_id: t.id, title: value })
      // a write of the title it already has changes nothing and doesn't make it manual: step aside first
      if (t.title === title) await put(`${title} `)
      await put(title)
      return true
    } catch (e) {
      // only the title route itself being refused (off, or an older server) stops the tries; a missing thread doesn't
      if (/^POST .*\/title: 40[34]$/.test(String((e as Error).message))) titlesAllowed = false
      return false
    }
  }

  async function call(method: string, path: string, body?: unknown, missingOk = false) {
    const t = d.target()
    // the key never goes in a log: only in this header
    const headers: Record<string, string> = { 'content-type': 'application/json', ...(t.key ? { authorization: `Bearer ${t.key}` } : {}) }
    const r = await d.fetch(t.url + path, { method, headers, ...(body === undefined ? {} : { body: JSON.stringify(body) }) })
    if (r.ok || (missingOk && r.status === 404)) return r.ok ? r.json().catch(() => ({})) : {}
    throw new Error(`${method} ${path}: ${r.status}`)
  }

  /** false: not ready yet (or gone); throws when Nowledge can't be reached or says no */
  async function send(id: string): Promise<boolean> {
    const m = d.store.meeting(id)
    if (!m || m.trashedAt != null || m.state === 'prepared') return false
    if (m.state === 'recording' || d.busy(id)) { waiting.add(id); return false }
    waiting.delete(id)
    const was = index.meetings[id] ?? {}
    const entry: Entry = { ...was }
    const folder = folderOf(id)
    const space = await spaceFor(folder)
    const segments = d.store.segments(id)
    if (segments.length) {
      const thread = threadPayload(m, segments)
      const h = hash(thread)
      if (h !== was.thread || space !== was.space) {
        // a thread only ever gains messages: a transcript edited since (names, hidden lines) is sent again whole
        if (was.thread && h !== was.thread) await call('DELETE', `/threads/${encodeURIComponent(thread.thread_id)}?space_id=${encodeURIComponent(was.space ?? DEFAULT_SPACE)}`, undefined, true)
        // the same thread sent to another Space moves there
        const r = await call('POST', '/threads/import', { ...thread, space_id: space }) as { success?: boolean; results?: Array<{ success?: boolean }> }
        if (r.success === false || r.results?.some((x) => x.success === false)) throw new Error('thread import refused')
        entry.thread = h
      }
    }
    entry.folder = folder; entry.space = space
    // the meeting's own title, kept through Nowledge's automatic review (best effort: a refusal never stops the sync)
    if (entry.thread && entry.titled !== m.title.trim() && m.title.trim()) {
      if (await ownTitle(threadId(m.id), space, m.title.trim())) entry.titled = m.title.trim()
    }
    const notes = notesPayload(m, d.store.notes(id), !!entry.thread)
    const memo = notes && { ...notes, space_id: space }
    if (memo) {
      const h = hash(memo)
      // the same id updates the memory in place
      if (h !== was.notes) { await call('POST', '/memories', memo); entry.notes = h }
    }
    index.meetings[id] = entry
    save()
    return true
  }

  async function run(ids: string[], progress?: (done: number, total: number) => void) {
    let sent = 0
    for (const [i, id] of ids.entries()) {
      try {
        if (await send(id)) sent++
        retry.delete(id)
        setFailed(false)
      } catch (e) {
        for (const rest of ids.slice(i)) retry.add(rest)
        setFailed(true, e)
        return { sent, failed: true }
      }
      progress?.(i + 1, ids.length)
    }
    return { sent, failed: false }
  }

  const serial = <T>(f: () => Promise<T>): Promise<T> => {
    const p = running.then(f, f)
    running = p.catch(() => {})
    return p
  }

  return {
    /** turned on: only meetings that change from now on */
    start() {
      index.cursor = head()
      waiting.clear(); retry.clear()
      save()
      setFailed(false)
    },
    tick: () => serial(async () => {
      if (!d.on()) return
      // once a run: threads sent before titles were kept, or whose meeting was renamed, get their title
      if (!titlesChecked) {
        titlesChecked = true
        for (const [id, e] of Object.entries(index.meetings)) {
          const title = d.store.meeting(id)?.title.trim()
          if (e.thread && title && e.titled !== title) debounce.touch(id, now())
        }
      }
      const top = head()
      if (top < index.cursor) { index.cursor = top; save() }
      if (top > index.cursor) {
        const rows = d.store.db.prepare('SELECT entity, entity_id FROM companion_changes WHERE seq > ? AND seq <= ?').all(index.cursor, top)
        for (const r of rows) if (ENTITIES.has(String(r.entity))) debounce.touch(String(r.entity_id), now())
        // folders are logged by folder: whichever sent meeting now files under another one moves
        if (rows.some((r) => FOLDERS.has(String(r.entity))))
          for (const [id, e] of Object.entries(index.meetings)) if (folderOf(id) !== (e.folder ?? '')) debounce.touch(id, now())
        index.cursor = top
        save()
      }
      const fresh = debounce.due(now())
      // while the server is down, changes wait with the rest until it's time to try again
      if (failed && now() - failedAt < (d.retryMs ?? 60_000)) { for (const id of fresh) retry.add(id); return }
      const due = new Set([...fresh, ...waiting, ...retry])
      if (due.size) await run([...due])
    }),
    /** every meeting outside the Trash, oldest first; one already there unchanged costs no call */
    sendEarlier: (progress?: (done: number, total: number) => void) => serial(async () => {
      if (!d.on()) return { sent: 0, failed: false }
      const ids = d.store.db.prepare("SELECT id FROM meetings WHERE trashed_at IS NULL AND state != 'prepared' ORDER BY started_at, rowid").all().map((r) => String(r.id))
      return run(ids, progress)
    }),
    /** the Space for meetings in no folder changed: those already sent move on the next tick */
    refile() { for (const [id, e] of Object.entries(index.meetings)) if (!e.folder) debounce.touch(id, now()) },
    /** whether the server answers, with its key: for Settings' Test connection */
    check: (): Promise<boolean> => call('GET', '/health').then(() => true, () => false),
    /** another server: it has none of what was sent, so everything counts as unsent and its Spaces are learnt again */
    forgetSent() { index.meetings = {}; spaces = new Map(); retry.clear(); save(); setFailed(false) },
    /** the server's Spaces by name, for the person to pick from; none when it can't be reached */
    spaces: (): Promise<string[]> => call('GET', '/spaces').then((r) => ((r as { spaces?: Space[] }).spaces ?? []).map((sp) => sp.name), () => []),
    status: (): NowledgeStatus => ({ failed }),
  }
}
