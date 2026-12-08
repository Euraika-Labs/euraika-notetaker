import { afterEach, beforeEach, describe, expect, it } from 'vitest'
import { createServer, type Server } from 'node:http'
import { createHmac } from 'node:crypto'
import { mkdtempSync, rmSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { openStore, type Store } from '../src/main/store'
import { createWebhookDispatcher, signBody, type StoredWebhook } from '../src/main/webhooks'

type Hit = { headers: Record<string, string | string[] | undefined>; body: string }

describe('webhooks', () => {
  let root: string, store: Store, server: Server, url: string, hits: Hit[], statuses: number[], now: number
  beforeEach(async () => {
    root = mkdtempSync(join(tmpdir(), 'euraika-notetaker-webhooks-'))
    store = openStore(join(root, 'db.sqlite'))
    hits = []; statuses = []; now = Date.UTC(2026, 2, 7, 10)
    server = createServer((req, res) => {
      let body = ''
      req.on('data', (c) => { body += c })
      req.on('end', () => { hits.push({ headers: req.headers, body }); res.statusCode = statuses.shift() ?? 200; res.end() })
    })
    await new Promise<void>((r) => server.listen(0, '127.0.0.1', r))
    url = `http://127.0.0.1:${(server.address() as { port: number }).port}/hook`
  })
  afterEach(() => { server.close(); store.db.close(); rmSync(root, { recursive: true, force: true }) })

  const make = (hooks: StoredWebhook[], extra: { busy?: boolean } = {}) => {
    const reports: Array<[string, boolean]> = []
    const dispatcher = createWebhookDispatcher({ store, indexFile: join(root, 'wh.json'), listConfigs: () => hooks, openSecret: (s) => s.replace(/^sealed:/, ''),
      busy: () => !!extra.busy, report: (id, r) => reports.push([id, r.ok]), now: () => now, quietMs: 0, backoffMs: 1 })
    return { dispatcher, reports }
  }
  const finishMeeting = () => {
    const m = store.createMeeting({ title: 'Planning', startedAt: now - 3600_000, endedAt: now - 1800_000, eventId: null, app: null, attendees: [{ name: 'Ann', email: 'ann@x.io' }], state: 'recording' })
    store.addSegments([{ meetingId: m.id, track: 'them', startMs: 0, endMs: 1000, text: 'Hello there', speaker: null }])
    store.setNotes(m.id, { mine: 'my line', enhanced: '## Summary' })
    store.updateMeeting(m.id, { state: 'done' })
    return m
  }

  it('posts a finished meeting once, signed with the secret', async () => {
    const { dispatcher, reports } = make([{ id: 'w1', url, enabled: true, secret: 'sealed:hunter2' }])
    dispatcher.start()
    const m = finishMeeting()
    await dispatcher.tick()
    expect(hits).toHaveLength(1)
    const sent = JSON.parse(hits[0].body)
    expect(sent.event).toBe('meeting.completed')
    expect(sent.meeting).toMatchObject({ id: m.id, title: 'Planning', summary: '## Summary', myNotes: 'my line', attendees: [{ name: 'Ann', email: 'ann@x.io' }] })
    expect(sent.meeting.transcript[0]).toMatchObject({ text: 'Hello there', speaker: 'Them' })
    expect(hits[0].headers['x-euraika-signature']).toBe(`sha256=${createHmac('sha256', 'hunter2').update(hits[0].body).digest('hex')}`)
    expect(reports).toEqual([['w1', true]])
    store.setNotes(m.id, { mine: 'edited' })
    await dispatcher.tick()
    expect(hits).toHaveLength(1)
  })

  it('sends no signature without a secret, and nothing for disabled webhooks', async () => {
    const { dispatcher } = make([{ id: 'w1', url, enabled: true }, { id: 'w2', url, enabled: false }])
    dispatcher.start(); finishMeeting()
    await dispatcher.tick()
    expect(hits).toHaveLength(1)
    expect(hits[0].headers['x-euraika-signature']).toBeUndefined()
  })

  it('waits while the notes are being written', async () => {
    const busy = { busy: true }
    const { dispatcher } = make([{ id: 'w1', url, enabled: true }], busy)
    dispatcher.start(); finishMeeting()
    await dispatcher.tick()
    expect(hits).toHaveLength(0)
    busy.busy = false
    await dispatcher.tick()
    expect(hits).toHaveLength(1)
  })

  it('retries a failing endpoint up to three times, then records the failure', async () => {
    statuses.push(500, 500, 500)
    const { dispatcher, reports } = make([{ id: 'w1', url, enabled: true }])
    expect(await dispatcher.test({ id: 'w1', url, enabled: true })).toEqual({ ok: false, status: 500, error: 'HTTP 500' })
    expect(hits).toHaveLength(3)
    expect(reports).toEqual([['w1', false]])
  })

  it('succeeds on a later try, and does not retry a plain 4xx', async () => {
    const { dispatcher } = make([])
    statuses.push(503, 200)
    expect((await dispatcher.test({ id: 'w', url, enabled: true })).ok).toBe(true)
    expect(hits).toHaveLength(2)
    hits.length = 0; statuses.push(404)
    expect((await dispatcher.test({ id: 'w', url, enabled: true })).ok).toBe(false)
    expect(hits).toHaveLength(1)
  })

  it('test ping carries its own event; non-http and credentialed addresses are refused', async () => {
    const { dispatcher } = make([])
    expect((await dispatcher.test({ id: 'w', url, enabled: false, secret: 'sealed:k' })).ok).toBe(true)
    expect(JSON.parse(hits[0].body).event).toBe('webhook.test')
    expect(hits[0].headers['x-euraika-signature']).toBe(signBody('k', hits[0].body))
    const bad = await dispatcher.test({ id: 'w', url: 'file:///etc/passwd', enabled: true })
    expect(bad.ok).toBe(false)
    const creds = await dispatcher.test({ id: 'w', url: 'https://user:pass@example.com/hook', enabled: true })
    expect(creds.ok).toBe(false)
    expect(hits).toHaveLength(1)
  })

  it('aborts hung webhook deliveries when timeoutMs elapses', async () => {
    const dispatcher = createWebhookDispatcher({
      store, indexFile: join(root, 'wh-timeout.json'), listConfigs: () => [], openSecret: (s) => s,
      busy: () => false, now: () => now, quietMs: 0, backoffMs: 1, timeoutMs: 30,
      fetchImpl: (_u, init) => new Promise((_resolve, reject) => {
        init.signal?.addEventListener('abort', () => reject(init.signal?.reason ?? new Error('aborted')))
      }),
    })
    const res = await dispatcher.test({ id: 'w', url, enabled: true })
    expect(res.ok).toBe(false)
    expect(res.error).toMatch(/timed out/i)
  })
})
