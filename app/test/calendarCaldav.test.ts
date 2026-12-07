import { afterEach, beforeEach, describe, expect, it } from 'vitest'
import { mkdtempSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { calendarData, discover, DavError, multistatus, xmlText, type DavFetch } from '../src/main/calendarLink/caldav'
import { createCalendarLinks } from '../src/main/calendarLink'

const at = Date.UTC(2026, 11, 8, 9, 0)
const ics = (uid: string, title: string, startMs: number, attendees = '') => `BEGIN:VCALENDAR\r\nVERSION:2.0\r\nPRODID:-//t//t//EN\r\nBEGIN:VEVENT\r\nUID:${uid}\r\nDTSTAMP:20261201T000000Z\r\nDTSTART:${new Date(startMs).toISOString().replace(/[-:]/g, '').replace(/\.\d+Z/, 'Z')}\r\nDTEND:${new Date(startMs + 1_800_000).toISOString().replace(/[-:]/g, '').replace(/\.\d+Z/, 'Z')}\r\nSUMMARY:${title}\r\nDESCRIPTION:Join https://kmeet.infomaniak.com/abc or https://meet.google.com/abc-defg-hij\r\n${attendees}END:VEVENT\r\nEND:VCALENDAR\r\n`

/**
 * A made-up CalDAV server in the shapes real ones answer in: Infomaniak/SabreDAV's d: prefix, upper-case D: and a
 * default namespace, a tasks-only list to leave out, calendar data in CDATA and as escaped text.
 */
function server(o: { password?: string; rootDav?: boolean; redirectWellKnown?: boolean; httpRedirect?: boolean } = {}) {
  const calls: Array<{ method: string; url: string; depth?: string; auth?: string; body?: string }> = []
  const respond = (status: number, text = '', location?: string) => ({ status, headers: { get: (n: string) => (n === 'location' ? location ?? null : null) }, text: async () => text })
  const fetch: DavFetch = async (url, init) => {
    calls.push({ method: init.method, url, depth: init.headers.depth, auth: init.headers.authorization, body: init.body })
    const path = new URL(url).pathname
    if (init.headers.authorization !== 'Basic ' + Buffer.from(`AB12345:${o.password ?? 'app-pass'}`).toString('base64')) return respond(401)
    if (path === '/.well-known/caldav') return o.httpRedirect ? respond(301, '', 'http://dav.example/dav/') : respond(301, '', '/dav/')
    if (path === '/' && o.rootDav === false) return respond(404)
    if ((path === '/' || path === '/dav/') && init.method === 'PROPFIND' && /current-user-principal/.test(init.body ?? ''))
      return respond(207, `<?xml version="1.0"?><d:multistatus xmlns:d="DAV:"><d:response><d:href>${path}</d:href><d:propstat><d:prop><d:current-user-principal><d:href>/principals/AB12345/</d:href></d:current-user-principal></d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response></d:multistatus>`)
    if (path === '/principals/AB12345/')
      return respond(207, `<D:multistatus xmlns:D="DAV:" xmlns:C="urn:ietf:params:xml:ns:caldav"><D:response><D:href>/principals/AB12345/</D:href><D:propstat><D:prop><C:calendar-home-set><D:href>/calendars/AB12345/</D:href></C:calendar-home-set></D:prop><D:status>HTTP/1.1 200 OK</D:status></D:propstat></D:response></D:multistatus>`)
    if (path === '/calendars/AB12345/' && init.method === 'PROPFIND')
      return respond(207, `<multistatus xmlns="DAV:" xmlns:cal="urn:ietf:params:xml:ns:caldav" xmlns:ical="http://apple.com/ns/ical/">
        <response><href>/calendars/AB12345/</href><propstat><prop><resourcetype><collection/></resourcetype><displayname>Home</displayname></prop><status>HTTP/1.1 200 OK</status></propstat></response>
        <response><href>/calendars/AB12345/work/</href><propstat><prop><resourcetype><collection/><cal:calendar/></resourcetype><displayname>Werk &amp; klanten</displayname><ical:calendar-color>#003369FF</ical:calendar-color><cal:supported-calendar-component-set><cal:comp name="VEVENT"/></cal:supported-calendar-component-set></prop><status>HTTP/1.1 200 OK</status></propstat></response>
        <response><href>/calendars/AB12345/todo/</href><propstat><prop><resourcetype><collection/><cal:calendar/></resourcetype><displayname>Taken</displayname><cal:supported-calendar-component-set><cal:comp name="VTODO"/></cal:supported-calendar-component-set></prop><status>HTTP/1.1 200 OK</status></propstat></response>
        <response><href>/calendars/AB12345/priv%C3%A9/</href><propstat><prop><resourcetype><collection/><cal:calendar/></resourcetype></prop><status>HTTP/1.1 200 OK</status></propstat><propstat><prop><displayname/></prop><status>HTTP/1.1 404 Not Found</status></propstat></response>
      </multistatus>`)
    if (init.method === 'REPORT' && path === '/calendars/AB12345/work/')
      return respond(207, `<d:multistatus xmlns:d="DAV:" xmlns:cal="urn:ietf:params:xml:ns:caldav">
        <d:response><d:href>/calendars/AB12345/work/1.ics</d:href><d:propstat><d:prop><cal:calendar-data><![CDATA[${ics('u1', 'Klantoverleg', at + 3_600_000, 'ATTENDEE;CN=Mina Peeters:mailto:mina@example.com\r\n')}]]></cal:calendar-data></d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>
        <d:response><d:href>/calendars/AB12345/work/2.ics</d:href><d:propstat><d:prop><cal:calendar-data>${ics('u2', 'Planning R&amp;D', at + 7_200_000).replace(/&(?!amp;)/g, '&amp;')}</cal:calendar-data></d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>
      </d:multistatus>`)
    if (init.method === 'REPORT') return respond(207, '<d:multistatus xmlns:d="DAV:"/>')
    return respond(404)
  }
  return { fetch, calls }
}
const auth = { user: 'AB12345', password: 'app-pass' }

describe('caldav', () => {
  it('reads multistatus whatever the prefix, and only its 200 properties', () => {
    const r = multistatus('<x:multistatus xmlns:x="DAV:"><x:response><x:href>/a/</x:href><x:propstat><x:prop><x:displayname>A</x:displayname></x:prop><x:status>HTTP/1.1 200 OK</x:status></x:propstat><x:propstat><x:prop><x:getetag/></x:prop><x:status>HTTP/1.1 404 Not Found</x:status></x:propstat></x:response></x:multistatus>')
    expect(r).toEqual([{ href: '/a/', props: '<x:displayname>A</x:displayname>' }])
    expect(xmlText('a &amp; b &lt;c&gt; &#233;&#x20AC; <![CDATA[<raw & kept>]]>')).toBe('a & b <c> é€ <raw & kept>')
  })

  it('finds the event calendars from the server address: principal, home, then calendars, tasks left out', async () => {
    const s = server()
    const found = await discover(s.fetch, 'https://sync.example/', auth)
    expect(found).toEqual([
      { href: 'https://sync.example/calendars/AB12345/work/', name: 'Werk & klanten', color: '#003369' },
      { href: 'https://sync.example/calendars/AB12345/priv%C3%A9/', name: 'privé', color: null },
    ])
    expect(s.calls.map((c) => `${c.method} ${new URL(c.url).pathname} ${c.depth}`)).toEqual([
      'PROPFIND / 0', 'PROPFIND /principals/AB12345/ 0', 'PROPFIND /calendars/AB12345/ 1'])
  })

  it('falls back to /.well-known/caldav and follows its redirect with the credentials kept', async () => {
    const s = server({ rootDav: false })
    expect(await discover(s.fetch, 'https://sync.example/', auth)).toHaveLength(2)
    expect(s.calls.map((c) => new URL(c.url).pathname)).toEqual(['/', '/.well-known/caldav', '/dav/', '/principals/AB12345/', '/calendars/AB12345/'])
    expect(s.calls.every((c) => c.auth?.startsWith('Basic '))).toBe(true)
  })

  it('says why it could not: a wrong password, or an https server sending the password to http', async () => {
    await expect(discover(server({ password: 'other' }).fetch, 'https://sync.example/', auth)).rejects.toEqual(new DavError('auth'))
    await expect(discover(server({ rootDav: false, httpRedirect: true }).fetch, 'https://sync.example/', auth)).rejects.toEqual(new DavError('unreachable'))
  })

  it("reads a calendar's events for a time range, CDATA and escaped text alike", async () => {
    const s = server()
    const texts = await calendarData(s.fetch, 'https://sync.example/calendars/AB12345/work/', auth, at, at + 86_400_000)
    expect(texts).toHaveLength(2)
    expect(texts[1]).toContain('SUMMARY:Planning R&D')
    expect(s.calls[0].body).toContain('<c:time-range start="20261208T090000Z" end="20261209T090000Z"/>')
  })
})

describe('calendar accounts', () => {
  let dir: string, file: string
  const seal = (p: string) => 'k:' + Buffer.from(p).toString('base64'), open = (s: string) => Buffer.from(s.slice(2), 'base64').toString()
  const make = (o: { fetch?: DavFetch; sealStrict?: (p: string) => string } = {}) =>
    createCalendarLinks({ file, get: async () => '', seal, open, sealStrict: o.sealStrict ?? seal, davFetch: o.fetch ?? server().fetch, now: () => at })
  beforeEach(() => { dir = mkdtempSync(join(tmpdir(), 'euraika-notetaker-caldav-')); file = join(dir, 'settings.json'); writeFileSync(file, '{}') })
  afterEach(() => rmSync(dir, { recursive: true, force: true }))

  it('signs in, keeps the account with its password sealed, and lists its calendars beside the links', async () => {
    const links = make()
    const got = await links.addAccount({ server: 'sync.example', user: 'AB12345', password: 'app-pass', name: 'Infomaniak' })
    expect(got).toMatchObject({ ok: true, name: 'Infomaniak', calendars: 2 })
    expect(links.status()).toBe('granted')
    expect(links.accounts()).toEqual([{ id: (got as { id: string }).id, name: 'Infomaniak', host: 'sync.example', user: 'AB12345', calendars: 2 }])
    const settings = JSON.parse(require('node:fs').readFileSync(file, 'utf8'))
    expect(JSON.stringify(settings)).not.toContain('app-pass')
    const calendars = await links.calendars()
    expect(calendars.map((c) => [c.name, c.source])).toEqual([['Werk & klanten', 'Infomaniak'], ['privé', 'Infomaniak']])
    expect((calendars[0] as { color?: string }).color).toBe('#003369')
  })

  it("merges an account's events as that calendar of that account, and leaves out a hidden one", async () => {
    const links = make()
    await links.addAccount({ server: 'https://sync.example/', user: 'AB12345', password: 'app-pass', name: 'Infomaniak' })
    const [work, prive] = await links.calendars()
    const events = await links.events(at, at + 86_400_000)
    expect(events.map((e) => e.title)).toEqual(['Klantoverleg', 'Planning R&D'])
    expect(events[0]).toMatchObject({ calendarId: work.id, calendar: 'Werk & klanten', calendarSource: 'Infomaniak', attendees: [{ name: 'Mina Peeters', email: 'mina@example.com' }] })
    expect(await links.events(at, at + 86_400_000, [], [work.id])).toEqual([])
    expect(prive.id).not.toBe(work.id)
  })

  it('reads the standing window once for the agenda and call detection alike', async () => {
    const s = server()
    const links = make({ fetch: s.fetch })
    await links.addAccount({ server: 'https://sync.example/', user: 'AB12345', password: 'app-pass' })
    s.calls.length = 0
    await links.events(at, at + 86_400_000)
    await links.events(at + 3_600_000, at + 7_200_000)
    expect(s.calls.filter((c) => c.method === 'REPORT' && c.url.endsWith('/work/'))).toHaveLength(1)
  })

  it('says why an account was not added: no keychain, a password over plain http, a wrong password', async () => {
    expect(await make({ sealStrict: () => { throw new Error('no keychain') } }).addAccount({ server: 'https://sync.example/', user: 'AB12345', password: 'app-pass' })).toEqual({ ok: false, error: 'no-keychain' })
    expect(await make().addAccount({ server: 'http://sync.example/', user: 'AB12345', password: 'app-pass' })).toEqual({ ok: false, error: 'bad-url' })
    expect(await make().addAccount({ server: 'https://sync.example/', user: 'AB12345', password: 'nope' })).toEqual({ ok: false, error: 'auth' })
  })

  it('removes an account with its calendars', async () => {
    const links = make()
    const got = await links.addAccount({ server: 'https://sync.example/', user: 'AB12345', password: 'app-pass' })
    links.removeAccount((got as { id: string }).id)
    expect(links.accounts()).toEqual([])
    expect(await links.calendars()).toEqual([])
    expect(links.status()).toBe('notDetermined')
  })
})
