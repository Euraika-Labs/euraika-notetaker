import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { mkdtempSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { openStore, type Store } from '../src/main/store'
import { createNowledgeSync, notesId, notesPayload, nowledgeTarget, threadId, threadPayload } from '../src/main/nowledge'
import type { Meeting } from '../src/shared/types'

const at = Date.UTC(2026, 2, 7, 9, 5)

describe('nowledgeTarget', () => {
  let root: string
  beforeEach(() => { root = mkdtempSync(join(tmpdir(), 'euraika-notetaker-nowledge-')) })
  afterEach(() => rmSync(root, { recursive: true, force: true }))
  it('uses the server and key Nowledge Mem itself is set up with', () => {
    writeFileSync(join(root, 'c.json'), JSON.stringify({ apiUrl: 'https://mem.lan:14443/remote-api/', apiKey: 'nmem_x' }))
    expect(nowledgeTarget(join(root, 'c.json'))).toEqual({ url: 'https://mem.lan:14443/remote-api', key: 'nmem_x' })
  })
  it('falls back to the app on this computer, with no key', () => {
    expect(nowledgeTarget(join(root, 'missing.json'))).toEqual({ url: 'http://127.0.0.1:14242' })
    writeFileSync(join(root, 'bad.json'), JSON.stringify({ apiUrl: 'file:///etc' }))
    expect(nowledgeTarget(join(root, 'bad.json'))).toEqual({ url: 'http://127.0.0.1:14242' })
  })
})

describe('createNowledgeSync', () => {
  let store: Store, root: string, now: number, on: boolean, busy: Set<string>, down: boolean, home: string
  let calls: Array<{ method: string; url: string; body?: any; auth?: string }>
  /** the title traffic (a GET of the thread, POST …/title), kept apart from the sync's own calls */
  let titleCalls: Array<{ method: string; url: string; body?: any; auth?: string }>
  /** the server's Spaces: made by POST /spaces, their id the name in lower case */
  let spaces: Array<{ id: string; name: string }>
  /** the server's threads: title and whether it is a manual one */
  let threads: Record<string, { title: string; manual: boolean }>
  /** NMEM_THREAD_TITLE_UPDATE_ENABLED is off: POST …/title answers 403 */
  let titleRouteOff: boolean
  const fetch = vi.fn(async (url: string, init: { method: string; headers: Record<string, string>; body?: string }) => {
    const body = init.body && JSON.parse(init.body)
    const titleCall = init.method !== 'DELETE' && /\/threads\/[^/?]+(\/title)?(\?|$)/.test(url) && !url.endsWith('/import')
    ;(titleCall ? titleCalls : calls).push({ method: init.method, url, body, auth: init.headers.authorization })
    if (down) throw new Error('ECONNREFUSED')
    const thread = /\/threads\/([^/?]+)(\/title)?/.exec(url)
    if (body?.thread_id && url.endsWith('/threads/import')) threads[body.thread_id] ??= { title: body.title, manual: false }
    if (thread && !url.endsWith('/import') && init.method !== 'DELETE') {
      const id = decodeURIComponent(thread[1])
      if (thread[2] && titleRouteOff) return { ok: false, status: 403, json: async () => ({ error_code: 'feature_disabled' }) }
      if (thread[2]) { if (threads[id].title !== body.title) threads[id] = { title: body.title, manual: true }; return { ok: true, status: 200, json: async () => ({ updated: true }) } }
      return { ok: true, status: 200, json: async () => ({ thread: { id: 'storage-' + id, title: threads[id]?.title, metadata: { nmem_manual_title: threads[id]?.manual } } }) }
    }
    if (url.endsWith('/spaces')) {
      if (init.method === 'POST') spaces.push({ id: body.name.toLowerCase().replace(/\W+/g, '-'), name: body.name })
      return { ok: true, status: 200, json: async () => ({ enabled: true, spaces }) }
    }
    return { ok: true, status: 200, json: async () => ({ success: true, results: [{ success: true }] }) }
  })
  const make = () => createNowledgeSync({ store, indexFile: join(root, 'nowledge.json'), on: () => on, busy: (id) => busy.has(id), homeSpace: () => home,
    target: () => ({ url: 'http://mem', key: 'k' }), fetch, now: () => now, quietMs: 1000, maxWaitMs: 5000, retryMs: 60_000 })
  const add = (title: string, over: Partial<Meeting> = {}) => store.createMeeting({ title, startedAt: at, endedAt: at + 60_000, eventId: null, app: null, attendees: [{ name: 'Mina', email: 'mina@example.com' }], state: 'done', ...over })
  const say = (id: string, track: 'me' | 'them', startMs: number, text: string, speaker: string | null = null) =>
    store.addSegments([{ meetingId: id, track, startMs, endMs: startMs + 500, text, speaker }])
  const settle = async (x: ReturnType<typeof make>) => { await x.tick(); now += 2000; await x.tick() }
  const paths = () => calls.map((c) => `${c.method} ${c.url.replace('http://mem', '')}`)

  beforeEach(() => {
    store = openStore(':memory:')
    root = mkdtempSync(join(tmpdir(), 'euraika-notetaker-nowledge-'))
    now = 0; on = true; busy = new Set(); down = false; calls = []; titleCalls = []; spaces = [{ id: 'default', name: 'Default' }]; home = ''; threads = {}; titleRouteOff = false
    vi.spyOn(console, 'error').mockImplementation(() => {})
  })
  afterEach(() => { vi.restoreAllMocks(); rmSync(root, { recursive: true, force: true }) })

  it('sends a finished meeting once as a thread and its notes as a linked memory, nothing from before it was turned on', async () => {
    add('Before')
    const x = make(); x.start()
    const m = add('Weekly sync')
    say(m.id, 'me', 0, 'Shall we start?'); say(m.id, 'them', 5000, 'Release first.', 'Mina')
    store.setNotes(m.id, { mine: 'ship it' })
    await settle(x)
    expect(paths()).toEqual(['POST /threads/import', 'POST /memories'])
    const [thread, memo] = calls
    expect(thread.auth).toBe('Bearer k')
    expect(thread.body).toMatchObject({ thread_id: threadId(m.id), title: 'Weekly sync', source: 'euraika-notetaker', participants: ['Mina'], space_id: 'default' })
    expect(thread.body.messages.map((x: { content: string }) => x.content)).toEqual(['**You** (0:00): Shall we start?', '**Mina** (0:05): Release first.'])
    expect(thread.body.messages[1].timestamp).toBe(new Date(at + 5000).toISOString())
    expect(memo.body).toMatchObject({ id: notesId(m.id), source_thread_id: threadId(m.id), event_start: '2026-03-07' })
    expect(memo.body.content).toContain('ship it')
    await settle(x)
    expect(calls).toHaveLength(2)
  })

  it('updates the memory in place when notes change, and resends an edited transcript whole', async () => {
    const x = make(); x.start()
    const m = add('Sync')
    say(m.id, 'them', 0, 'Hello', 'Mina'); store.setNotes(m.id, { mine: 'one' })
    await settle(x); calls = []
    store.setNotes(m.id, { mine: 'two' }); await settle(x)
    expect(paths()).toEqual(['POST /memories'])
    calls = []
    store.db.prepare('UPDATE segments SET speaker = ? WHERE meeting_id = ?').run('Mina B', m.id); await settle(x)
    expect(paths()).toEqual([`DELETE /threads/${threadId(m.id)}?space_id=default`, 'POST /threads/import'])
  })

  it('waits while recording or writing notes, skips the Trash, and sends nothing while off', async () => {
    const x = make(); x.start()
    const m = add('Live', { state: 'recording' }); say(m.id, 'me', 0, 'hi')
    await settle(x)
    expect(calls).toEqual([])
    store.updateMeeting(m.id, { state: 'done' }); busy.add(m.id); await settle(x)
    expect(calls).toEqual([])
    busy.delete(m.id); await x.tick()
    expect(paths()).toEqual(['POST /threads/import'])
    calls = []
    const gone = add('Gone'); say(gone.id, 'me', 0, 'x'); store.trashMeeting(gone.id)
    await settle(x)
    expect(calls).toEqual([])
    on = false
    const later = add('Later'); say(later.id, 'me', 0, 'y')
    await settle(x)
    expect(calls).toEqual([])
  })

  it('files a meeting in the Space of its first folder, made when missing, and moves it with its folder', async () => {
    const x = make(); x.start()
    const clients = store.createFolder('Clients'), team = store.createFolder('Team')
    const m = add('Kickoff'); say(m.id, 'them', 0, 'Hi', 'Mina'); store.setNotes(m.id, { mine: 'n' })
    store.addToFolder(clients.id, m.id); now += 1; store.addToFolder(team.id, m.id)
    await settle(x)
    expect(paths()).toEqual(['GET /spaces', 'POST /spaces', 'POST /threads/import', 'POST /memories'])
    expect(calls[1].body).toEqual({ name: 'Clients' })
    expect(calls[2].body.space_id).toBe('clients')
    expect(calls[3].body.space_id).toBe('clients')
    calls = []
    store.removeFromFolder(clients.id, m.id); await settle(x)
    // a known name needs no call; the thread is sent again to move, not deleted
    expect(paths()).toEqual(['GET /spaces', 'POST /spaces', 'POST /threads/import', 'POST /memories'])
    expect(calls[2].body.space_id).toBe('team')
    calls = []
    store.removeFromFolder(team.id, m.id); await settle(x)
    expect(paths()).toEqual(['POST /threads/import', 'POST /memories'])
    expect(calls[0].body.space_id).toBe('default')
    calls = []
    store.renameFolder(clients.id, 'Customers'); await settle(x)
    expect(calls).toEqual([])
  })

  it('sends earlier meetings on request, oldest first, skipping the Trash and what is already there', async () => {
    const old = add('Old', { startedAt: at - 86_400_000 }); say(old.id, 'me', 0, 'old')
    const gone = add('Gone'); say(gone.id, 'me', 0, 'x'); store.trashMeeting(gone.id)
    const x = make(); x.start()
    const recent = add('Recent'); say(recent.id, 'me', 0, 'new')
    await settle(x)
    expect(calls.map((c) => c.body?.title)).toEqual(['Recent'])
    calls = []
    const steps: string[] = []
    expect(await x.sendEarlier((done, total) => steps.push(`${done}/${total}`))).toEqual({ sent: 2, failed: false })
    expect(calls.map((c) => c.body?.title)).toEqual(['Old'])
    expect(steps).toEqual(['1/2', '2/2'])
    on = false
    expect(await x.sendEarlier()).toEqual({ sent: 0, failed: false })
  })

  it('files meetings in no folder in the Space picked for them, made when missing, and moves them when it changes', async () => {
    home = 'Meetings'
    const x = make(); x.start()
    const m = add('Standup'); say(m.id, 'me', 0, 'hi')
    await settle(x)
    expect(paths()).toEqual(['GET /spaces', 'POST /spaces', 'POST /threads/import'])
    expect(calls[2].body.space_id).toBe('meetings')
    calls = []
    home = ''; x.refile(); await settle(x)
    expect(paths()).toEqual(['POST /threads/import'])
    expect(calls[0].body.space_id).toBe('default')
    expect(await x.spaces()).toEqual(['Default', 'Meetings'])
  })

  it('checks the server, and after a switch to another server sends everything again', async () => {
    const x = make(); x.start()
    const m = add('Sync'); say(m.id, 'me', 0, 'hi')
    await settle(x)
    expect(await x.check()).toBe(true)
    expect(calls.at(-1)).toMatchObject({ method: 'GET', url: 'http://mem/health', auth: 'Bearer k' })
    calls = []
    await x.sendEarlier()
    expect(calls).toEqual([])
    x.forgetSent()
    await x.sendEarlier()
    expect(paths()).toEqual(['POST /threads/import'])
    down = true
    expect(await x.check()).toBe(false)
  })

  it("makes the meeting's title the thread's own, so Nowledge's review keeps it, and a refused title route never stops the sync", async () => {
    const x = make(); x.start()
    const m = add('Weekly sync'); say(m.id, 'me', 0, 'hi')
    await settle(x)
    // imported with the title already: a same-title write isn't a manual one, so it steps aside and back
    expect(titleCalls.filter((c) => c.url.endsWith('/title')).map((c) => c.body)).toEqual([
      { space_id: 'default', expected_storage_id: `storage-${threadId(m.id)}`, title: 'Weekly sync ' },
      { space_id: 'default', expected_storage_id: `storage-${threadId(m.id)}`, title: 'Weekly sync' }])
    expect(threads[threadId(m.id)]).toEqual({ title: 'Weekly sync', manual: true })
    titleCalls = []
    store.setNotes(m.id, { mine: 'later' }); await settle(x)
    expect(titleCalls).toEqual([])
    // the title route is off on another server: the meeting still goes, once, without a retry storm
    titleRouteOff = true; calls = []; titleCalls = []
    const n = add('Retro'); say(n.id, 'me', 0, 'x')
    await settle(x)
    expect(paths()).toEqual(['POST /threads/import'])
    expect(titleCalls.filter((c) => c.url.endsWith('/title'))).toHaveLength(1)
    expect(threads[threadId(n.id)].manual).toBe(false)
    expect(x.status().failed).toBe(false)
    // and later meetings don't ask again this run
    titleCalls = []
    const o = add('Planning'); say(o.id, 'me', 0, 'y'); await settle(x)
    expect(titleCalls).toEqual([])
  })

  it('when the server is down, tries again a minute later with everything that waited', async () => {
    const x = make(); x.start()
    const a = add('A'); say(a.id, 'me', 0, 'a')
    down = true; await settle(x)
    expect(x.status().failed).toBe(true)
    const b = add('B'); say(b.id, 'me', 0, 'b')
    calls = []; await settle(x)
    expect(calls).toEqual([])
    down = false; now += 60_000; await x.tick()
    expect(x.status().failed).toBe(false)
    expect(calls.map((c) => c.body.title).sort()).toEqual(['A', 'B'])
  })
})

describe('payloads', () => {
  const m = { id: 'm1', title: 'T', startedAt: at, endedAt: null, attendees: [{ name: ' ' }], app: null } as unknown as Meeting
  it('leaves blank attendees out and joins one voice into one turn', () => {
    const p = threadPayload(m, [
      { id: 1, meetingId: 'm1', track: 'them', startMs: 0, endMs: 500, text: 'one', speaker: 'A' },
      { id: 2, meetingId: 'm1', track: 'them', startMs: 600, endMs: 900, text: 'two', speaker: 'A' },
    ] as never)
    expect(p.participants).toEqual([])
    expect(p.messages).toHaveLength(1)
    expect(p.messages[0].metadata).toMatchObject({ speaker: 'A', start_ms: 0, end_ms: 900 })
  })
  it('has no memory without notes', () => {
    expect(notesPayload(m, { mine: '  ', enhanced: null } as never, true)).toBeNull()
  })
})
