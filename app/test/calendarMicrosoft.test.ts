import { afterEach, beforeEach, describe, expect, it } from 'vitest'
import { mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import type { DavFetch } from '../src/main/calendarLink/caldav'
import { idTokenUser, toRawEvent, type Listen } from '../src/main/calendarLink/microsoft'
import { createCalendarLinks } from '../src/main/calendarLink'

const at = Date.UTC(2026, 11, 8, 9, 0)
const cfg = { clientId: 'client', login: 'https://login.test/oauth', graph: 'https://graph.test/v1' }
const idToken = (claims: object) => `x.${Buffer.from(JSON.stringify(claims)).toString('base64url')}.y`
const graphEvent = (o: Record<string, unknown> = {}) => ({
  id: 'AAMk1', iCalUId: 'uid-1', subject: 'Weekly sync', isAllDay: false, isCancelled: false,
  start: { dateTime: '2026-12-08T10:00:00.0000000', timeZone: 'UTC' }, end: { dateTime: '2026-12-08T10:30:00.0000000', timeZone: 'UTC' },
  organizer: { emailAddress: { name: 'Dana Smith', address: 'Dana@Example.com' } },
  attendees: [{ emailAddress: { name: 'Bert', address: 'bert@euraika.net' } }, { emailAddress: { name: 'Sam', address: 'sam@example.com' } }],
  onlineMeeting: { joinUrl: 'https://teams.microsoft.com/l/meetup-join/abc' }, location: { displayName: 'Room 1' },
  body: { content: 'Agenda' }, responseStatus: { response: 'accepted' }, ...o,
})

/** Microsoft's sign-in and Graph, as far as Euraika-Notetaker uses them */
function microsoft(o: { refreshFails?: boolean; denied?: boolean; calendarsStatus?: number } = {}) {
  const calls: Array<{ url: string; body?: string; auth?: string }> = []
  let issued = 0
  const respond = (status: number, body: unknown) => ({ status, headers: { get: () => null }, text: async () => JSON.stringify(body) })
  const fetch: DavFetch = async (url, init) => {
    calls.push({ url, body: init.body, auth: init.headers.authorization })
    if (url === `${cfg.login}/token`) {
      const form = new URLSearchParams(init.body)
      if (form.get('grant_type') === 'refresh_token' && o.refreshFails) return respond(400, { error: 'invalid_grant' })
      if (form.get('grant_type') === 'authorization_code' && (form.get('code') !== 'the-code' || !form.get('code_verifier'))) return respond(400, { error: 'invalid_grant' })
      issued++
      return respond(200, { access_token: `access-${issued}`, refresh_token: `refresh-${issued}`, expires_in: 3600, token_type: 'Bearer',
        id_token: idToken({ name: 'Bert Colemont', preferred_username: 'Bert@Euraika.net' }) })
    }
    if (!init.headers.authorization?.startsWith('Bearer access-')) return respond(401, {})
    if (url.startsWith(`${cfg.graph}/me/calendars?`)) return o.calendarsStatus ? respond(o.calendarsStatus, {}) : respond(200, { value: [
      { id: 'cal-1', name: 'Calendar', hexColor: '#e74856' }, { id: 'cal-2', name: 'Birthdays', hexColor: '' }] })
    if (url.startsWith(`${cfg.graph}/me/calendars/cal-1/calendarView?`)) {
      const page = new URL(url).searchParams.get('page')
      return page ? respond(200, { value: [graphEvent({ iCalUId: 'uid-2', subject: 'Second page', start: { dateTime: '2026-12-09T10:00:00' }, end: { dateTime: '2026-12-09T11:00:00' } })] })
        : respond(200, { value: [graphEvent(), graphEvent({ iCalUId: 'uid-allday', isAllDay: true })], '@odata.nextLink': `${url}&page=2` })
    }
    if (url.startsWith(`${cfg.graph}/me/calendars/cal-2/calendarView?`)) return respond(200, { value: [] })
    return respond(404, {})
  }
  /** the browser: Microsoft redirects back with a code (or a refusal) for the state it was given */
  const listen: Listen = async (state) => {
    let answer!: (r: { code: string | null; error: string | null }) => void
    const reply = new Promise<{ code: string | null; error: string | null } | null>((r) => { answer = r })
    return { uri: 'http://localhost:5555/microsoft', reply, close: () => {}, answer: (url: string) => {
      const q = new URL(url).searchParams
      expect(q.get('state')).toBe(state)
      answer(o.denied ? { code: null, error: 'access_denied' } : { code: 'the-code', error: null })
    } } as Awaited<ReturnType<Listen>>
  }
  return { fetch, listen, calls }
}

describe('Microsoft events', () => {
  it('come out in the shape calendar links give: UTC times, people without me, the Teams link, declined and solo', () => {
    const e = toRawEvent(graphEvent(), 'bert@euraika.net')!
    expect(e).toMatchObject({ id: 'uid-1|2026-12-08T10:00:00.000Z', externalId: 'uid-1', title: 'Weekly sync', start: '2026-12-08T10:00:00.000Z',
      end: '2026-12-08T10:30:00.000Z', conference: 'https://teams.microsoft.com/l/meetup-join/abc', location: 'Room 1', notes: 'Agenda', me: 'bert@euraika.net' })
    expect(e.attendees).toEqual([{ name: 'Dana Smith', email: 'dana@example.com' }, { name: 'Sam', email: 'sam@example.com' }])
    expect(e.declined).toBeUndefined()
    expect(toRawEvent(graphEvent({ responseStatus: { response: 'declined' } }), null)!.declined).toBe(true)
    expect(toRawEvent(graphEvent({ attendees: [] }), null)!.solo).toBe(true)
    expect(toRawEvent(graphEvent({ isAllDay: true }), null)).toBeNull()
    expect(toRawEvent(graphEvent({ isCancelled: true }), null)).toBeNull()
  })
  it('read who signed in from the id token', () => {
    expect(idTokenUser(idToken({ name: 'Bert', preferred_username: 'Bert@Euraika.net' }))).toEqual({ name: 'Bert', email: 'bert@euraika.net' })
    expect(idTokenUser(idToken({ name: 'Live user', preferred_username: 'not-an-address' }))).toEqual({ name: 'Live user', email: null })
    expect(idTokenUser('garbage')).toEqual({ name: null, email: null })
  })
})

describe('Microsoft 365 accounts', () => {
  let dir: string, file: string
  const seal = (p: string) => 'k:' + Buffer.from(p).toString('base64'), open = (s: string) => Buffer.from(s.slice(2), 'base64').toString()
  let clock = at
  const make = (m: ReturnType<typeof microsoft>, o: { sealStrict?: (p: string) => string } = {}) =>
    createCalendarLinks({ file, get: async () => '', seal, open, sealStrict: o.sealStrict ?? seal, davFetch: m.fetch, microsoft: { ...cfg, listen: (s, sig) => m.listen(s, sig) }, now: () => clock })
  beforeEach(() => { clock = at; dir = mkdtempSync(join(tmpdir(), 'euraika-notetaker-ms-')); file = join(dir, 'settings.json'); writeFileSync(file, '{}') })
  afterEach(() => rmSync(dir, { recursive: true, force: true }))

  /** sign in, the browser answering with whatever Microsoft would */
  async function signIn(links: ReturnType<typeof make>, m: ReturnType<typeof microsoft>, signal = new AbortController().signal) {
    let answer: ((url: string) => void) | undefined
    const listen = m.listen
    m.listen = async (state, s) => { const l = await listen(state, s); answer = (l as unknown as { answer(u: string): void }).answer; return l }
    const opened: string[] = []
    const result = await links.addMicrosoft(async (url) => { opened.push(url); answer!(url) }, signal)
    return { result, opened }
  }

  it('signs in with PKCE, keeps only the sealed refresh token, and lists and reads its calendars', async () => {
    const m = microsoft()
    const links = make(m)
    const { result, opened } = await signIn(links, m)
    expect(result).toEqual({ ok: true, id: expect.any(String), name: 'bert@euraika.net', calendars: 2 })
    const auth = new URL(opened[0])
    expect(auth.origin + auth.pathname).toBe(`${cfg.login}/authorize`)
    expect(auth.searchParams.get('code_challenge_method')).toBe('S256')
    expect(auth.searchParams.get('scope')).toContain('Calendars.Read')
    const saved = readFileSync(file, 'utf8')
    expect(saved).not.toContain('refresh-1')
    expect(saved).not.toContain('access-1')
    expect(links.accounts()).toEqual([{ id: expect.any(String), name: 'bert@euraika.net', host: 'Microsoft 365', user: 'bert@euraika.net', calendars: 2 }])
    expect((await links.calendars()).map((c) => [c.name, c.source])).toEqual([['Calendar', 'bert@euraika.net'], ['Birthdays', 'bert@euraika.net']])
    const events = await links.events(at - 3_600_000, at + 2 * 86_400_000)
    expect(events.map((e) => e.title)).toEqual(['Weekly sync', 'Second page'])
    expect(events[0]).toMatchObject({ calendar: 'Calendar', calendarSource: 'bert@euraika.net', me: 'bert@euraika.net' })
    expect(events[0].attendees.map((a) => a.email)).toEqual(['dana@example.com', 'sam@example.com'])
  })

  it('refreshes the access token when it runs out and keeps the new refresh token, sealed', async () => {
    const m = microsoft()
    const links = make(m)
    await signIn(links, m)
    clock = at + 2 * 3_600_000
    links.invalidate()
    await links.events(at, at + 86_400_000)
    const refreshed = m.calls.filter((c) => c.url === `${cfg.login}/token` && new URLSearchParams(c.body).get('grant_type') === 'refresh_token')
    expect(refreshed.map((c) => new URLSearchParams(c.body).get('refresh_token'))).toEqual(['refresh-1'])
    const stored = JSON.parse(readFileSync(file, 'utf8')).calendarAccounts[0].password
    expect(open(stored)).toBe('refresh-2')
  })

  it('a refresh token Microsoft no longer takes leaves the calendars unavailable, never an error', async () => {
    const m = microsoft()
    const links = make(m)
    await signIn(links, m)
    m.calls.length = 0
    const failing = microsoft({ refreshFails: true })
    const later = createCalendarLinks({ file, get: async () => '', seal, open, sealStrict: seal, davFetch: failing.fetch, microsoft: cfg, now: () => at })
    const unavailable: string[] = []
    expect(await later.events(at, at + 86_400_000, unavailable)).toEqual([])
    expect(unavailable).toContain('bert@euraika.net')
  })

  it('says when Microsoft or the organization refused, and keeps nothing', async () => {
    const m = microsoft({ denied: true })
    const links = make(m)
    expect((await signIn(links, m)).result).toEqual({ ok: false, error: 'denied' })
    expect(links.accounts()).toEqual([])
    const forbidden = microsoft({ calendarsStatus: 403 })
    const links2 = make(forbidden)
    expect((await signIn(links2, forbidden)).result).toEqual({ ok: false, error: 'denied' })
    expect(links2.accounts()).toEqual([])
  })

  it('refuses without a keychain, before opening the browser', async () => {
    const m = microsoft()
    const links = make(m, { sealStrict: () => { throw new Error('no keychain') } })
    const { result, opened } = await signIn(links, m)
    expect(result).toEqual({ ok: false, error: 'no-keychain' })
    expect(opened).toEqual([])
  })

  it('signing in again as the same person replaces the account instead of listing it twice; removing it forgets it', async () => {
    const m = microsoft()
    const links = make(m)
    await signIn(links, m)
    await signIn(links, m)
    expect(links.accounts()).toHaveLength(1)
    links.removeAccount(links.accounts()[0].id)
    expect(links.accounts()).toEqual([])
    expect(await links.calendars()).toEqual([])
  })

  it('is off without a client id', () => {
    const m = microsoft()
    const links = createCalendarLinks({ file, get: async () => '', seal, open, davFetch: m.fetch, microsoft: { clientId: '' } })
    expect(links.microsoftAvailable()).toBe(false)
    expect(make(m).microsoftAvailable()).toBe(true)
  })
})
