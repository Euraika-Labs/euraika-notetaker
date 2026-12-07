/**
 * CalDAV (RFC 4791, discovery RFC 6764): a calendar account the person signs into in Euraika-Notetaker itself, as
 * Infomaniak, iCloud, Nextcloud or Fastmail offer one. From the server's address it finds the person's calendars and
 * reads their events for a time range; the events' iCal goes through the same reader as a calendar link (ics.ts).
 * Pure apart from the fetch it is given. No XML library: a multistatus answer is read for the few properties used,
 * whatever namespace prefix the server picks.
 */

export type DavFetch = (url: string, init: { method: string; headers: Record<string, string>; body?: string; redirect?: 'manual' }) =>
  Promise<{ status: number; headers: { get(name: string): string | null }; text(): Promise<string> }>
export type DavAuth = { user: string; password: string }
export type DavCalendar = { href: string; name: string; color: string | null }
export class DavError extends Error {
  constructor(readonly kind: 'unreachable' | 'auth' | 'not-dav' | 'no-calendars') { super(kind) }
}

const PROPFIND_PRINCIPAL = '<?xml version="1.0"?><d:propfind xmlns:d="DAV:"><d:prop><d:current-user-principal/></d:prop></d:propfind>'
const PROPFIND_HOME = '<?xml version="1.0"?><d:propfind xmlns:d="DAV:" xmlns:c="urn:ietf:params:xml:ns:caldav"><d:prop><c:calendar-home-set/></d:prop></d:propfind>'
const PROPFIND_CALENDARS = '<?xml version="1.0"?><d:propfind xmlns:d="DAV:" xmlns:c="urn:ietf:params:xml:ns:caldav" xmlns:a="http://apple.com/ns/ical/"><d:prop><d:resourcetype/><d:displayname/><a:calendar-color/><c:supported-calendar-component-set/></d:prop></d:propfind>'
const stamp = (ms: number) => new Date(ms).toISOString().replace(/[-:]/g, '').replace(/\.\d+Z$/, 'Z')
const REPORT = (from: number, to: number) => `<?xml version="1.0"?><c:calendar-query xmlns:d="DAV:" xmlns:c="urn:ietf:params:xml:ns:caldav"><d:prop><c:calendar-data/></d:prop><c:filter><c:comp-filter name="VCALENDAR"><c:comp-filter name="VEVENT"><c:time-range start="${stamp(from)}" end="${stamp(to)}"/></c:comp-filter></c:comp-filter></c:filter></c:calendar-query>`

const entities: Record<string, string> = { amp: '&', lt: '<', gt: '>', quot: '"', apos: "'" }
/** XML text: CDATA kept as is, entities and character references decoded */
export function xmlText(raw: string): string {
  return raw.replace(/<!\[CDATA\[([\s\S]*?)\]\]>|&(#x[0-9a-f]+|#\d+|\w+);/gi, (m, cdata: string | undefined, ent: string | undefined) => {
    if (cdata !== undefined) return cdata
    if (ent!.startsWith('#x') || ent!.startsWith('#X')) return String.fromCodePoint(parseInt(ent!.slice(2), 16))
    if (ent!.startsWith('#')) return String.fromCodePoint(parseInt(ent!.slice(1), 10))
    return entities[ent!.toLowerCase()] ?? m
  })
}
/** the elements named `local` (any prefix or none), as [attributes-and-content] strings */
const elements = (xml: string, local: string): string[] => {
  const re = new RegExp(`<(?:[\\w.-]+:)?${local}(?:\\s[^>]*)?(?:/>|>([\\s\\S]*?)</(?:[\\w.-]+:)?${local}\\s*>)`, 'gi')
  return [...xml.matchAll(re)].map((m) => m[1] ?? '')
}
const first = (xml: string, local: string) => elements(xml, local)[0]
const hrefIn = (xml: string | undefined) => (xml === undefined ? undefined : first(xml, 'href')?.trim())

/** a multistatus answer's responses: each one's href and the properties of its 200 propstat */
export function multistatus(xml: string): Array<{ href: string; props: string }> {
  return elements(xml, 'response').map((r) => {
    const ok = elements(r, 'propstat').filter((p) => /\b200\b/.test(first(p, 'status') ?? '200'))
    return { href: xmlText(first(r, 'href')?.trim() ?? ''), props: ok.map((p) => first(p, 'prop') ?? '').join('') }
  })
}

/** Ask, following redirects by hand (a fetch drops the Authorization header on another host) */
async function dav(fetch: DavFetch, url: string, method: string, auth: DavAuth, body: string, depth: '0' | '1'): Promise<{ url: string; text: string }> {
  const authorization = 'Basic ' + Buffer.from(`${auth.user}:${auth.password}`).toString('base64')
  for (let hops = 0; hops < 5; hops++) {
    let r
    try {
      r = await fetch(url, { method, redirect: 'manual', body,
        headers: { authorization, depth, 'content-type': 'application/xml; charset=utf-8', accept: 'application/xml, text/xml' } })
    } catch { throw new DavError('unreachable') }
    const to = r.headers.get('location')
    if (r.status >= 300 && r.status < 400 && to) {
      const next = new URL(to, url)
      // never hand the password to another scheme: an https server sending us to http stays unanswered
      if (new URL(url).protocol === 'https:' && next.protocol !== 'https:') throw new DavError('unreachable')
      url = next.toString(); continue
    }
    if (r.status === 401 || r.status === 403) throw new DavError('auth')
    if (r.status !== 207) throw new DavError(r.status === 404 || r.status === 405 || r.status === 501 ? 'not-dav' : 'unreachable')
    return { url, text: await r.text() }
  }
  throw new DavError('unreachable')
}

/**
 * The person's calendars on a server: its address (or the /.well-known/caldav one) → their principal → its calendar
 * home → the collections there that hold events. Throws a DavError saying which step failed.
 */
export async function discover(fetch: DavFetch, server: string, auth: DavAuth): Promise<DavCalendar[]> {
  let principal: { url: string; text: string } | undefined
  let lastError: unknown
  for (const start of [server, new URL('/.well-known/caldav', server).toString()]) {
    try { principal = await dav(fetch, start, 'PROPFIND', auth, PROPFIND_PRINCIPAL, '0'); if (hrefIn(first(principal.text, 'current-user-principal'))) break }
    catch (e) { lastError = e; if (e instanceof DavError && e.kind === 'auth') throw e }
  }
  const principalHref = principal && hrefIn(first(principal.text, 'current-user-principal'))
  if (!principal || !principalHref) throw lastError instanceof DavError ? lastError : new DavError('not-dav')
  const principalUrl = new URL(xmlText(principalHref), principal.url).toString()
  const home = await dav(fetch, principalUrl, 'PROPFIND', auth, PROPFIND_HOME, '0')
  const homeHref = hrefIn(first(home.text, 'calendar-home-set'))
  if (!homeHref) throw new DavError('no-calendars')
  const homeUrl = new URL(xmlText(homeHref), home.url).toString()
  const list = await dav(fetch, homeUrl, 'PROPFIND', auth, PROPFIND_CALENDARS, '1')
  const calendars = multistatus(list.text).filter(({ props }) => {
    const type = first(props, 'resourcetype') ?? ''
    if (!/<(?:[\w.-]+:)?calendar[\s/>]/i.test(type)) return false
    // a calendar that lists its components and leaves out VEVENT holds only tasks or journals
    const comps = first(props, 'supported-calendar-component-set')
    return comps === undefined || /name="VEVENT"/i.test(comps)
  }).map(({ href, props }) => ({
    href: new URL(href, list.url).toString(),
    name: xmlText(first(props, 'displayname') ?? '').trim() || decodeURIComponent(href.replace(/\/$/, '').split('/').pop() ?? '') || 'Calendar',
    color: (xmlText(first(props, 'calendar-color') ?? '').trim().match(/^#[0-9a-f]{6}/i) ?? [null])[0],
  }))
  if (!calendars.length) throw new DavError('no-calendars')
  return calendars
}

/** each event's iCal (one VCALENDAR per event, as CalDAV keeps them) overlapping [fromMs, toMs) */
export async function calendarData(fetch: DavFetch, calendarUrl: string, auth: DavAuth, fromMs: number, toMs: number): Promise<string[]> {
  const r = await dav(fetch, calendarUrl, 'REPORT', auth, REPORT(fromMs, toMs), '1')
  return multistatus(r.text).map(({ props }) => xmlText(first(props, 'calendar-data') ?? '').trim()).filter((t) => /BEGIN:VCALENDAR/i.test(t))
}
