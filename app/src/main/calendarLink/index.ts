import { calendarAddress as normalize } from '../../shared/calendarLink'
export { normalize }
import { createHash, randomUUID } from 'node:crypto'
import { loadSettings, updateSettings } from '../settings'
import { CalendarTooBig } from './get'
import { icsFeed, type IcsFeed, type RawEvent } from './ics'
import { calendarData, DavError, discover, type DavCalendar, type DavFetch } from './caldav'
import * as ms from './microsoft'

/**
 * Calendar links: Windows and Linux have no system calendar Euraika-Notetaker can read, so the person pastes their calendar's
 * private iCal address (Google's "Secret address in iCal format", Outlook's published calendar). It is kept only on
 * this computer, sealed with the system keychain where there is one, and read from here every few minutes. The events
 * come out in the Mac helper's shape, so the agenda, call detection and attendees work as on a Mac (calendar.ts).
 */

export type LinkError = 'bad-url' | 'unreachable' | 'not-calendar' | 'public-address' | 'too-big'
export type AddResult = { ok: true; id: string; name: string } | { ok: false; error: LinkError }
type Stored = { id: string; name: string; host: string; url: string }

/** CalDAV accounts (caldav.ts): signed into here, each with the calendars found on it */
export type AccountError = 'bad-url' | 'unreachable' | 'auth' | 'not-dav' | 'no-calendars' | 'no-keychain' | 'denied' | 'cancelled'
export type AddAccountResult = { ok: true; id: string; name: string; calendars: number } | { ok: false; error: AccountError }
type StoredCalendar = { id: string; href: string; name: string; color: string | null }
/** caldav: password is the account's password, href a calendar's address. microsoft: password is the sealed refresh token, href Graph's calendar id */
type StoredAccount = { id: string; kind: 'caldav' | 'microsoft'; name: string; host: string; server: string; user: string; password: string; calendars: StoredCalendar[] }
/** the calendars an account has are looked up again this often, so a new one shows up */
const REDISCOVER_MS = 30 * 60_000
/** the span read in one go for the agenda and call detection, refreshed every REFRESH_MS */
const WINDOW_BACK_MS = 7 * 86_400_000, WINDOW_AHEAD_MS = 31 * 86_400_000
const calendarIdOf = (accountId: string, href: string) => `${accountId}:${createHash('sha1').update(href).digest('hex').slice(0, 12)}`

/** how long a fetched feed is used before asking for it again */
export const REFRESH_MS = 5 * 60_000


export function createCalendarLinks(d: {
  file: string
  get: (url: string) => Promise<string>
  /** keep the address from being readable in settings.json: the system keychain (safeStorage), or as it is without one */
  seal: (plain: string) => string
  open: (sealed: string) => string
  /** an account password: sealed with the system keychain, or refused (throws) where there is none */
  sealStrict?: (plain: string) => string
  /** CalDAV's requests (PROPFIND, REPORT) */
  davFetch?: DavFetch
  /** Microsoft 365 (microsoft.ts): off without a client id */
  microsoft?: ms.MicrosoftConfig & { listen?: ms.Listen }
  now?: () => number
}) {
  const now = d.now ?? Date.now
  // the feed is kept parsed with its text (#79: parsing it on every read, each minute, froze the app)
  const cache = new Map<string, { text: string; at: number; feed?: IcsFeed }>()
  const stored = (): Stored[] => loadSettings(d.file).calendarLinks ?? []
  const accounts = (): StoredAccount[] => loadSettings(d.file).calendarAccounts ?? []
  const saveAccounts = (list: StoredAccount[]) => updateSettings(d.file, { calendarAccounts: list })
  const authOf = (a: StoredAccount) => { try { return { user: a.user, password: d.open(a.password) } } catch { return null } }
  /** a Microsoft account's access token, kept in memory; the rotated refresh token goes back into settings */
  const msAccess = new Map<string, { access: string; expires: number }>()
  /** a refresh under way, shared by the account's calendars read at the same time */
  const msRefreshing = new Map<string, Promise<string | null>>()
  function accessOf(a: StoredAccount): Promise<string | null> {
    const hit = msAccess.get(a.id)
    if (hit && hit.expires > now()) return Promise.resolve(hit.access)
    const running = msRefreshing.get(a.id) ?? renewAccess(a).finally(() => msRefreshing.delete(a.id))
    msRefreshing.set(a.id, running)
    return running
  }
  async function renewAccess(a: StoredAccount): Promise<string | null> {
    const auth = authOf(a)
    if (!auth || !d.davFetch || !d.microsoft?.clientId) return null
    const t = await ms.refresh(d.davFetch, d.microsoft, auth.password)
    msAccess.set(a.id, { access: t.access, expires: now() + t.expiresIn * 1000 - 60_000 })
    if (t.refresh !== auth.password) {
      try { const sealed = (d.sealStrict ?? d.seal)(t.refresh); saveAccounts(accounts().map((x) => (x.id === a.id ? { ...x, password: sealed } : x))) } catch { /* the old one keeps working for a while */ }
    }
    return t.access
  }
  /** the calendars on an account, as found on its server */
  async function findCalendars(a: StoredAccount): Promise<StoredCalendar[]> {
    if (a.kind === 'microsoft') {
      const access = await accessOf(a)
      if (!access) throw new Error('signed out')
      return (await ms.calendars(d.davFetch!, d.microsoft!, access)).map((c) => ({ id: calendarIdOf(a.id, c.id), href: c.id, name: c.name, color: c.color }))
    }
    const auth = authOf(a)
    if (!auth || !d.davFetch) throw new Error('no password')
    return (await discover(d.davFetch, a.server, auth)).map((c) => ({ id: calendarIdOf(a.id, c.href), href: c.href, name: c.name, color: c.color }))
  }
  /** one calendar's events in a span */
  async function readCalendar(a: StoredAccount, c: StoredCalendar, from: number, to: number): Promise<RawEvent[]> {
    if (a.kind === 'microsoft') {
      const access = await accessOf(a)
      if (!access) throw new Error('signed out')
      return (await ms.events(d.davFetch!, d.microsoft!, access, c.href, from, to, a.user.includes('@') ? a.user.toLowerCase() : null))
        .map((e) => ({ ...e, calendarId: c.id, calendar: c.name, calendarSource: a.name }))
    }
    const auth = authOf(a)
    if (!auth || !d.davFetch) throw new Error('no password')
    return toEvents(await calendarData(d.davFetch, c.href, auth, from, to), a, c, from, to)
  }
  const discovered = new Map<string, number>()
  /** per calendar: its standing window, and other spans asked for (a day further on in the agenda) */
  const davCache = new Map<string, { from: number; to: number; at: number; events: RawEvent[] }[]>()

  /** an account calendar's events from its iCal, labelled as that calendar of that account */
  const toEvents = (texts: string[], a: StoredAccount, c: StoredCalendar, from: number, to: number): RawEvent[] =>
    texts.flatMap((t) => {
      try {
        return icsFeed(t, { id: c.id, name: c.name }).events(from, to)
          .map((e) => ({ ...e, calendarId: c.id, calendar: c.name, calendarSource: a.name, me: e.me ?? (a.user.includes('@') ? a.user.toLowerCase() : null) }))
      } catch { return [] }
    })

  /** the calendars on the account again, at most every REDISCOVER_MS, keeping ids so choices in Settings stay */
  async function refreshCalendars(a: StoredAccount): Promise<StoredAccount> {
    if (now() - (discovered.get(a.id) ?? 0) < REDISCOVER_MS || !d.davFetch) return a
    discovered.set(a.id, now())
    try {
      const next = { ...a, calendars: await findCalendars(a) }
      saveAccounts(accounts().map((x) => (x.id === a.id ? next : x)))
      return next
    } catch { return a }
  }

  async function accountEvents(a: StoredAccount, c: StoredCalendar, from: number, to: number, unavailable?: string[]): Promise<RawEvent[]> {
    const spans = davCache.get(c.id) ?? []
    const hit = spans.find((s) => s.from <= from && s.to >= to && now() - s.at < REFRESH_MS)
    if (hit) return hit.events.filter((e) => Date.parse(e.start) < to && Date.parse(e.end) > from)
    const stale = spans.find((s) => s.from <= from && s.to >= to)
    const fallback = () => { unavailable?.push(a.name); return stale ? stale.events.filter((e) => Date.parse(e.start) < to && Date.parse(e.end) > from) : [] }
    if (!d.davFetch) return fallback()
    // the standing window when the span is within it, so the agenda and call detection share one request
    const t = now(), standing = from >= t - WINDOW_BACK_MS && to <= t + WINDOW_AHEAD_MS
    const [qFrom, qTo] = standing ? [t - WINDOW_BACK_MS, t + WINDOW_AHEAD_MS] : [from, to]
    try {
      const events = await readCalendar(a, c, qFrom, qTo)
      davCache.set(c.id, [{ from: qFrom, to: qTo, at: now(), events }, ...spans.filter((s) => s !== stale && (s.from !== qFrom || s.to !== qTo))].slice(0, 8))
      return events.filter((e) => Date.parse(e.start) < to && Date.parse(e.end) > from)
    } catch (e) {
      console.warn('calendar account: could not read', a.host, e instanceof Error ? e.message : e)
      return fallback()
    }
  }
  const urlOf = (l: Stored) => { try { return d.open(l.url) } catch { return null } }

  /** the feed's text: the cached copy for five minutes, a fresh one after, the last good copy when that fails */
  async function feed(l: Stored, unavailable?: string[]): Promise<IcsFeed | null> {
    const hit = cache.get(l.id)
    const parsed = (c: { text: string; feed?: IcsFeed }) => (c.feed ??= icsFeed(c.text, { id: l.id, name: l.name }))
    if (hit && now() - hit.at < REFRESH_MS) return parsed(hit)
    const url = urlOf(l)
    const last = () => {
      unavailable?.push(l.name)
      return hit ? parsed(hit) : null
    }
    if (!url) return last()
    try {
      const t = await d.get(url)
      const entry = { text: t, at: now(), feed: icsFeed(t, { id: l.id, name: l.name }) }
      cache.set(l.id, entry)
      return entry.feed
    } catch (e) {
      console.warn('calendar link: could not read', l.host, e instanceof Error ? e.message : e)
      return last()
    }
  }

  return {
    /** Recheck an accepted reminder against its source without losing the agenda's offline copy. */
    invalidate() { for (const hit of cache.values()) hit.at = -Infinity; for (const spans of davCache.values()) for (const s of spans) s.at = -Infinity },
    /** the connected calendars, never their addresses */
    list: () => stored().map(({ id, name, host }) => ({ id, name, host })),
    status: (): 'granted' | 'notDetermined' => (stored().length || accounts().length ? 'granted' : 'notDetermined'),
    /** the connected accounts, never their passwords */
    accounts: () => accounts().map(({ id, name, host, user, calendars }) => ({ id, name, host, user, calendars: calendars.length })),
    /** Sign in: find the person's calendars on the server, then keep the account with its password sealed */
    async addAccount(o: { server: string; user: string; password: string; name?: string }): Promise<AddAccountResult> {
      let server: URL
      try { server = new URL(o.server.trim().includes('://') ? o.server.trim() : `https://${o.server.trim()}`) } catch { return { ok: false, error: 'bad-url' } }
      // a password goes over https only, or to this computer
      if (server.protocol !== 'https:' && !(server.protocol === 'http:' && ['localhost', '127.0.0.1', '[::1]'].includes(server.hostname))) return { ok: false, error: 'bad-url' }
      const user = o.user.trim()
      if (!user || !o.password || !d.davFetch) return { ok: false, error: 'auth' }
      let sealed: string
      try { sealed = (d.sealStrict ?? d.seal)(o.password) } catch { return { ok: false, error: 'no-keychain' } }
      let found: DavCalendar[]
      try { found = await discover(d.davFetch, server.toString(), { user, password: o.password }) } catch (e) {
        return { ok: false, error: e instanceof DavError ? e.kind : 'unreachable' }
      }
      const id = randomUUID()
      const name = o.name?.trim() || `${user} (${server.hostname})`
      const account: StoredAccount = { id, kind: 'caldav', name, host: server.hostname, server: server.toString(), user, password: sealed,
        calendars: found.map((c) => ({ id: calendarIdOf(id, c.href), href: c.href, name: c.name, color: c.color })) }
      saveAccounts([...accounts(), account])
      discovered.set(id, now())
      return { ok: true, id, name, calendars: found.length }
    },
    /** whether Microsoft 365 sign-in is on in this build */
    microsoftAvailable: () => !!(d.microsoft?.clientId && d.davFetch),
    /** Sign in with Microsoft in the browser, then keep the account with its refresh token sealed */
    async addMicrosoft(openBrowser: (url: string) => Promise<void>, signal: AbortSignal): Promise<AddAccountResult> {
      if (!d.microsoft?.clientId || !d.davFetch) return { ok: false, error: 'unreachable' }
      const seal = d.sealStrict ?? d.seal
      try { seal('check') } catch { return { ok: false, error: 'no-keychain' } }
      let got: Awaited<ReturnType<typeof ms.signIn>>
      try { got = await ms.signIn(d.davFetch, d.microsoft, openBrowser, signal, d.microsoft.listen) } catch (e) {
        if (signal.aborted) return { ok: false, error: 'cancelled' }
        return { ok: false, error: e instanceof ms.MicrosoftError ? e.kind : 'unreachable' }
      }
      const id = randomUUID()
      const user = got.user.email ?? got.user.name ?? 'Microsoft'
      // the same person signed in again replaces their earlier account, so its calendars aren't listed twice
      const earlier = accounts().find((a) => a.kind === 'microsoft' && a.user === user)
      const account: StoredAccount = { id, kind: 'microsoft', name: user, host: 'Microsoft 365', server: '', user, password: seal(got.tokens.refresh), calendars: [] }
      msAccess.set(id, { access: got.tokens.access, expires: now() + got.tokens.expiresIn * 1000 - 60_000 })
      try { account.calendars = await findCalendars(account) } catch (e) {
        msAccess.delete(id)
        return { ok: false, error: e instanceof ms.MicrosoftError ? e.kind : 'unreachable' }
      }
      if (!account.calendars.length) { msAccess.delete(id); return { ok: false, error: 'no-calendars' } }
      saveAccounts([...accounts().filter((a) => a.id !== earlier?.id), account])
      if (earlier) { for (const c of earlier.calendars) davCache.delete(c.id); msAccess.delete(earlier.id) }
      discovered.set(id, now())
      return { ok: true, id, name: user, calendars: account.calendars.length }
    },
    accountCalendarIds: () => accounts().flatMap((a) => a.calendars.map((c) => c.id)),
    removeAccount(id: string) {
      const gone = accounts().find((a) => a.id === id)
      for (const c of gone?.calendars ?? []) davCache.delete(c.id)
      discovered.delete(id); msAccess.delete(id)
      saveAccounts(accounts().filter((a) => a.id !== id))
    },
    async add(raw: string): Promise<AddResult> {
      const url = normalize(raw)
      if (!url) return { ok: false, error: 'bad-url' }
      // Google's public address only answers for a public calendar; work accounts often have no secret one to use instead
      const publicGoogle = url.hostname === 'calendar.google.com' && /\/public\/[^/]*\.ics$/i.test(url.pathname)
      let t: string
      try { t = await d.get(url.toString()) } catch (e) {
        // reached, but more than Euraika-Notetaker reads (#146): saying it couldn't be reached sent people checking their connection
        if (e instanceof CalendarTooBig) return { ok: false, error: 'too-big' }
        return { ok: false, error: publicGoogle ? 'public-address' : 'unreachable' }
      }
      const id = randomUUID()
      // parsed once here, and kept: a feed with years of history takes a moment to read
      const ref = { id, name: '' }
      let f: IcsFeed
      try { f = icsFeed(t, ref) } catch { return { ok: false, error: publicGoogle ? 'public-address' : 'not-calendar' } }
      const host = url.hostname
      const label = ref.name = f.name ?? host
      updateSettings(d.file, { calendarLinks: [...stored(), { id, name: label, host, url: d.seal(url.toString()) }] })
      cache.set(id, { text: t, at: now(), feed: f })
      return { ok: true, id, name: label }
    },
    remove(id: string) {
      cache.delete(id)
      updateSettings(d.file, { calendarLinks: stored().filter((l) => l.id !== id) })
    },
    /** one per link, as calendar.ts's calendars() gives the Mac's */
    async calendars() {
      const fresh = await Promise.all(accounts().map(refreshCalendars))
      return [...stored().map((l) => ({ id: l.id, name: l.name, source: l.host })),
        ...fresh.flatMap((a) => a.calendars.map((c) => ({ id: c.id, name: c.name, source: a.name, ...(c.color ? { color: c.color } : {}) })))]
    },
    /** every link's events between two times; a link that can't be read gives none, never an error */
    async events(fromMs: number, toMs: number, unavailable?: string[], hidden: string[] = []): Promise<RawEvent[]> {
      const all = await Promise.all(stored().filter(l => !hidden.includes(l.id)).map(async (l) => {
        try {
          const f = await feed(l, unavailable)
          return f ? f.events(fromMs, toMs) : []
        } catch { unavailable?.push(l.name); return [] }
      }))
      const fromAccounts = await Promise.all(accounts().flatMap((a) => a.calendars.filter((c) => !hidden.includes(c.id))
        .map((c) => accountEvents(a, c, fromMs, toMs, unavailable).catch(() => []))))
      return [...all.flat(), ...fromAccounts.flat()]
    },
  }
}
export type CalendarLinks = ReturnType<typeof createCalendarLinks>
