import { createHmac, randomUUID } from 'node:crypto'
import { readFileSync, renameSync, writeFileSync } from 'node:fs'
import type { DatabaseSync } from 'node:sqlite'
import { isValidWebhookUrl } from '../shared/webhooks'
import { Debounce } from './autoExport'
import type { Store } from './store'

/**
 * Outbound webhooks: each finished meeting is POSTed once, as JSON, to every enabled webhook. Driven by the same change
 * log as Nowledge sync (companion_changes), so every write path counts. Off by having no enabled webhook.
 */

/** A webhook as kept in settings: the secret is sealed */
export type StoredWebhook = { id: string; url: string; enabled: boolean; secret?: string; lastStatus?: 'ok' | 'error'; lastError?: string; lastAt?: number }
export type WebhookResult = { ok: boolean; status?: number; error?: string }
type FetchLike = (url: string, init: { method: string; headers: Record<string, string>; body: string; signal?: AbortSignal }) => Promise<{ ok: boolean; status: number }>

const ENTITIES = new Set(['meeting', 'notes', 'segments'])
const ATTEMPTS = 3
const DEFAULT_TIMEOUT_MS = 15_000

/** the header value receivers check against their own HMAC-SHA256 of the raw body */
export const signBody = (secret: string, body: string) => `sha256=${createHmac('sha256', secret).update(body).digest('hex')}`

export function createWebhookDispatcher(d: {
  store: Pick<Store, 'meeting' | 'notes' | 'segments'> & { db: DatabaseSync }
  /** in app data */
  indexFile: string
  listConfigs: () => StoredWebhook[]
  openSecret: (sealed: string) => string
  /** its notes are being written: wait for them */
  busy: (id: string) => boolean
  /** told after each delivery to a configured webhook, to keep lastStatus / lastError / lastAt */
  report?: (id: string, r: WebhookResult, at: number) => void
  fetchImpl?: FetchLike
  now?: () => number
  quietMs?: number
  maxWaitMs?: number
  /** the wait before the second try; doubles after that */
  backoffMs?: number
  /** per-request timeout in ms (defaults to 15_000) */
  timeoutMs?: number
}) {
  const now = d.now ?? Date.now
  const timeoutMs = d.timeoutMs ?? DEFAULT_TIMEOUT_MS
  const send: FetchLike = d.fetchImpl ?? ((url, init) => fetch(url, init))
  const debounce = new Debounce(d.quietMs ?? 4000, d.maxWaitMs ?? 60_000)
  const waiting = new Set<string>()
  let running: Promise<unknown> = Promise.resolve()

  type Index = { cursor: number; sent: string[] }
  const load = (): Index => {
    try {
      const j = JSON.parse(readFileSync(d.indexFile, 'utf8'))
      return { cursor: Number(j.cursor) || 0, sent: Array.isArray(j.sent) ? j.sent.map(String) : [] }
    } catch { return { cursor: 0, sent: [] } }
  }
  const index = load()
  const save = () => {
    const tmp = `${d.indexFile}.${randomUUID()}.tmp`
    writeFileSync(tmp, JSON.stringify(index))
    renameSync(tmp, d.indexFile)
  }
  const head = () => Number(d.store.db.prepare('SELECT COALESCE(MAX(seq), 0) AS seq FROM companion_changes').get()?.seq ?? 0)

  /** one POST, tried up to 3 times with growing waits; a 4xx other than 408/429 won't change by trying again */
  async function post(w: StoredWebhook, payload: unknown): Promise<WebhookResult> {
    if (!isValidWebhookUrl(w.url)) return { ok: false, error: 'Not an http(s) address' }
    const body = JSON.stringify(payload)
    const headers: Record<string, string> = { 'content-type': 'application/json', 'user-agent': 'Euraika-Notetaker' }
    if (w.secret) {
      try { headers['x-euraika-signature'] = signBody(d.openSecret(w.secret), body) } catch { return { ok: false, error: 'The secret could not be read' } }
    }
    let result: WebhookResult = { ok: false }
    for (let n = 0; n < ATTEMPTS; n++) {
      if (n) await new Promise((r) => setTimeout(r, (d.backoffMs ?? 1000) * 2 ** (n - 1)))
      const controller = new AbortController()
      const timer = setTimeout(() => controller.abort(new Error(`Request timed out after ${timeoutMs} ms`)), timeoutMs)
      try {
        const r = await send(w.url, { method: 'POST', headers, body, signal: controller.signal })
        result = r.ok ? { ok: true, status: r.status } : { ok: false, status: r.status, error: `HTTP ${r.status}` }
        if (r.ok || (r.status >= 400 && r.status < 500 && r.status !== 408 && r.status !== 429)) break
      } catch (e) { result = { ok: false, error: (e as Error)?.message || 'Could not connect' } }
      finally { clearTimeout(timer) }
    }
    return result
  }
  const deliver = async (w: StoredWebhook, payload: unknown) => {
    const r = await post(w, payload)
    try { d.report?.(w.id, r, now()) } catch (e) { console.error('webhooks: could not record the result', e) }
    return r
  }

  function payloadFor(id: string) {
    const m = d.store.meeting(id)!
    const notes = d.store.notes(id)
    const folders = d.store.db.prepare('SELECT f.name FROM folder_meetings fm JOIN folders f ON f.id = fm.folder_id WHERE fm.meeting_id = ? ORDER BY fm.added_at, f.name').all(id).map((r) => String(r.name))
    return { event: 'meeting.completed', timestamp: new Date(now()).toISOString(),
      meeting: { id, title: m.title, startedAt: new Date(m.startedAt).toISOString(), endedAt: m.endedAt ? new Date(m.endedAt).toISOString() : null,
        attendees: m.attendees.map((a) => ({ name: a.name, email: a.email })), folders,
        summary: notes.enhanced ?? '', myNotes: notes.mine,
        transcript: d.store.segments(id).filter((s) => !s.hidden && s.text.trim()).map((s) => ({ speaker: s.speaker ?? (s.track === 'me' ? 'Me' : 'Them'), track: s.track, startMs: s.startMs, endMs: s.endMs, text: s.text })) } }
  }

  /** false: not ready yet (or not one to send) */
  async function dispatch(id: string): Promise<boolean> {
    const m = d.store.meeting(id)
    if (!m || m.trashedAt != null || m.state === 'prepared' || index.sent.includes(id)) return false
    if (m.state === 'recording' || d.busy(id)) { waiting.add(id); return false }
    waiting.delete(id)
    const targets = d.listConfigs().filter((w) => w.enabled)
    if (!targets.length) return false
    // marked first: a slow endpoint never makes the same meeting go out twice
    index.sent.push(id); save()
    const payload = payloadFor(id)
    await Promise.all(targets.map((w) => deliver(w, payload)))
    return true
  }

  const serial = <T>(f: () => Promise<T>): Promise<T> => {
    const p = running.then(f, f)
    running = p.catch(() => {})
    return p
  }

  return {
    /** only meetings that change from now on */
    start() { index.cursor = head(); waiting.clear(); save() },
    tick: () => serial(async () => {
      if (!d.listConfigs().some((w) => w.enabled)) return
      const top = head()
      if (top < index.cursor) { index.cursor = top; save() }
      if (top > index.cursor) {
        for (const r of d.store.db.prepare('SELECT entity, entity_id FROM companion_changes WHERE seq > ? AND seq <= ?').all(index.cursor, top))
          if (ENTITIES.has(String(r.entity))) debounce.touch(String(r.entity_id), now())
        index.cursor = top; save()
      }
      for (const id of new Set([...debounce.due(now()), ...waiting])) {
        try { await dispatch(id) } catch (e) { console.error('webhooks: dispatch failed', id, e) }
      }
    }),
    /** a ping to one webhook, whatever its on/off state */
    test: (w: StoredWebhook): Promise<WebhookResult> => deliver(w, { event: 'webhook.test', timestamp: new Date(now()).toISOString() }),
  }
}
export type WebhookDispatcher = ReturnType<typeof createWebhookDispatcher>
