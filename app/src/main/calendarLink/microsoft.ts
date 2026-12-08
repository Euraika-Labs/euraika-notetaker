import { createHash, randomBytes } from 'node:crypto'
import { createServer } from 'node:http'
import type { AddressInfo } from 'node:net'
import type { DavFetch } from './caldav'
import type { RawEvent } from './ics'

/**
 * Microsoft 365 and Outlook.com calendars through Microsoft Graph, read only (Calendars.Read). The person signs in in
 * their browser (OAuth with PKCE, answered on a port on this computer); Euraika-Notetaker keeps only the refresh token,
 * sealed with the system keychain. Euraika's app registration is a public client, so there is no secret to ship.
 */

/** Euraika's Entra app registration (multi-tenant and personal accounts, redirect http://localhost); '' turns the option off */
export const MICROSOFT_CLIENT_ID = ''
const LOGIN = 'https://login.microsoftonline.com/common/oauth2/v2.0'
const GRAPH = 'https://graph.microsoft.com/v1.0'
const SCOPE = 'offline_access openid profile email Calendars.Read'

export class MicrosoftError extends Error {
  /** denied: the person or their organization said no; auth: signed out (sign in again); unreachable: anything else */
  constructor(readonly kind: 'denied' | 'auth' | 'unreachable') { super(kind) }
}
export type MicrosoftConfig = { clientId: string; login?: string; graph?: string }
/** expiresIn: seconds the access token is good for */
export type MicrosoftTokens = { access: string; refresh: string; expiresIn: number }
export type MicrosoftCalendar = { id: string; name: string; color: string | null }

/** the loopback answer: only this attempt's path and state count; anything else on that port gets a 404 */
async function loopback(state: string, signal: AbortSignal) {
  let finish!: (r: { code: string | null; error: string | null } | null) => void
  const reply = new Promise<{ code: string | null; error: string | null } | null>((r) => { finish = r })
  const server = createServer((req, res) => {
    const url = new URL(req.url || '/', 'http://localhost')
    const ours = req.method === 'GET' && url.pathname === '/microsoft' && url.searchParams.get('state') === state
    res.writeHead(ours ? 200 : 404, { 'Content-Type': 'text/plain; charset=utf-8', 'Cache-Control': 'no-store', 'Referrer-Policy': 'no-referrer', 'Connection': 'close' })
    res.end(ours ? 'Return to Euraika-Notetaker.' : '')
    if (ours) finish({ code: url.searchParams.get('code'), error: url.searchParams.get('error') })
  })
  const close = () => { server.close(); server.closeAllConnections(); finish(null) }
  await new Promise<void>((resolve, reject) => { server.once('error', reject); server.listen(0, '127.0.0.1', resolve) })
  server.on('error', close)
  signal.addEventListener('abort', close, { once: true })
  // Entra accepts any port on http://localhost for a desktop app; the browser falls back to 127.0.0.1 when ::1 refuses
  return { uri: `http://localhost:${(server.address() as AddressInfo).port}/microsoft`, reply, close: () => { signal.removeEventListener('abort', close); close() } }
}
export type Listen = typeof loopback

async function token(fetch: DavFetch, c: MicrosoftConfig, form: Record<string, string>): Promise<MicrosoftTokens & { idToken?: string }> {
  let r
  try {
    r = await fetch(`${c.login ?? LOGIN}/token`, { method: 'POST', redirect: 'manual', headers: { 'content-type': 'application/x-www-form-urlencoded' },
      body: new URLSearchParams({ ...form, client_id: c.clientId, scope: SCOPE }).toString() })
  } catch { throw new MicrosoftError('unreachable') }
  const body = await r.text().then((t) => { try { return JSON.parse(t) } catch { return {} } }, () => ({}))
  if (r.status !== 200) {
    if (body.error === 'invalid_grant' || body.error === 'interaction_required') throw new MicrosoftError('auth')
    throw new MicrosoftError(body.error === 'access_denied' || body.error === 'consent_required' || body.error === 'unauthorized_client' ? 'denied' : 'unreachable')
  }
  if (typeof body.access_token !== 'string' || typeof body.refresh_token !== 'string') throw new MicrosoftError('unreachable')
  return { access: body.access_token, refresh: body.refresh_token, expiresIn: Number(body.expires_in) || 3600,
    idToken: typeof body.id_token === 'string' ? body.id_token : undefined }
}

/** who signed in, from the id token the token endpoint gave us directly (over TLS, so not checked again) */
export function idTokenUser(idToken: string | undefined): { name: string | null; email: string | null } {
  try {
    const claims = JSON.parse(Buffer.from(idToken!.split('.')[1], 'base64url').toString('utf8'))
    const email = [claims.email, claims.preferred_username].find((v) => typeof v === 'string' && v.includes('@')) ?? null
    return { name: typeof claims.name === 'string' && claims.name.trim() ? claims.name.trim() : null, email: email?.toLowerCase() ?? null }
  } catch { return { name: null, email: null } }
}

/** Sign in in the browser: returns the tokens and who signed in. Throws a MicrosoftError. */
export async function signIn(fetch: DavFetch, c: MicrosoftConfig, open: (url: string) => Promise<void>, signal: AbortSignal, listen: Listen = loopback) {
  const verifier = randomBytes(48).toString('base64url')
  const state = randomBytes(32).toString('base64url')
  const callback = await listen(state, signal)
  try {
    const url = new URL(`${c.login ?? LOGIN}/authorize`)
    url.search = new URLSearchParams({ client_id: c.clientId, response_type: 'code', redirect_uri: callback.uri, scope: SCOPE, state,
      prompt: 'select_account', code_challenge_method: 'S256', code_challenge: createHash('sha256').update(verifier).digest('base64url') }).toString()
    await open(url.href)
    const reply = await callback.reply
    if (!reply || reply.error || !reply.code) throw new MicrosoftError('denied')
    const got = await token(fetch, c, { grant_type: 'authorization_code', code: reply.code, redirect_uri: callback.uri, code_verifier: verifier })
    return { tokens: { access: got.access, refresh: got.refresh, expiresIn: got.expiresIn }, user: idTokenUser(got.idToken) }
  } finally { callback.close() }
}

/** a new access token; Microsoft usually hands out a new refresh token with it, which replaces the old one */
export const refresh = (fetch: DavFetch, c: MicrosoftConfig, refreshToken: string): Promise<MicrosoftTokens> =>
  token(fetch, c, { grant_type: 'refresh_token', refresh_token: refreshToken }).then(({ access, refresh, expiresIn }) => ({ access, refresh, expiresIn }))

/** every page of a Graph list, at most `pages` of them */
async function graphList(fetch: DavFetch, c: MicrosoftConfig, access: string, url: string, pages = 20): Promise<any[]> {
  const out: any[] = []
  for (let next: string | undefined = url, i = 0; next && i < pages; i++) {
    // only Graph's own next links are followed, so the access token never goes elsewhere
    if (!next.startsWith(c.graph ?? GRAPH)) break
    let r
    try {
      r = await fetch(next, { method: 'GET', redirect: 'manual',
        headers: { authorization: `Bearer ${access}`, accept: 'application/json', prefer: 'outlook.timezone="UTC", outlook.body-content-type="text"' } })
    } catch { throw new MicrosoftError('unreachable') }
    if (r.status === 401) throw new MicrosoftError('auth')
    if (r.status === 403) throw new MicrosoftError('denied')
    if (r.status !== 200) throw new MicrosoftError('unreachable')
    const body = JSON.parse(await r.text())
    out.push(...(Array.isArray(body.value) ? body.value : []))
    next = typeof body['@odata.nextLink'] === 'string' ? body['@odata.nextLink'] : undefined
  }
  return out
}

export async function calendars(fetch: DavFetch, c: MicrosoftConfig, access: string): Promise<MicrosoftCalendar[]> {
  const list = await graphList(fetch, c, access, `${c.graph ?? GRAPH}/me/calendars?$select=id,name,hexColor&$top=100`)
  return list.filter((x) => typeof x.id === 'string').map((x) => ({ id: x.id, name: typeof x.name === 'string' && x.name.trim() ? x.name.trim() : 'Calendar',
    color: typeof x.hexColor === 'string' && /^#[0-9a-f]{6}$/i.test(x.hexColor) ? x.hexColor : null }))
}

const utc = (dt: unknown) => (typeof dt === 'string' ? Date.parse(/[zZ]|[+-]\d\d:\d\d$/.test(dt) ? dt : dt + 'Z') : NaN)
const person = (p: any) => ({ name: typeof p?.emailAddress?.name === 'string' && p.emailAddress.name.trim() ? p.emailAddress.name.trim() : null,
  email: typeof p?.emailAddress?.address === 'string' && p.emailAddress.address.includes('@') ? p.emailAddress.address.toLowerCase() : null })

/** Graph's event in the shape ics.ts gives (the Mac helper's): null for all-day, cancelled or unreadable ones */
export function toRawEvent(e: any, me: string | null): Omit<RawEvent, 'calendarId' | 'calendar' | 'calendarSource'> | null {
  const s = utc(e?.start?.dateTime), end = utc(e?.end?.dateTime)
  if (e?.isAllDay || e?.isCancelled || !Number.isFinite(s) || !Number.isFinite(end)) return null
  const organizer = person(e.organizer)
  const seen = new Set<string>()
  const attendees = [organizer, ...(Array.isArray(e.attendees) ? e.attendees.map(person) : [])].filter((p) => {
    const key = p.email ?? p.name
    if (!key || seen.has(key) || (me && p.email === me)) return false
    seen.add(key); return true
  }).map((p) => ({ name: p.name ?? p.email, email: p.email }))
  const others = (Array.isArray(e.attendees) ? e.attendees.map(person) : []).filter((p: { email: string | null }) => p.email !== organizer.email)
  const uid = typeof e.iCalUId === 'string' && e.iCalUId ? e.iCalUId : String(e.id)
  const text = (v: unknown) => (typeof v === 'string' && v.trim() ? v.trim() : null)
  return {
    id: `${uid}|${new Date(s).toISOString()}`, externalId: uid, title: text(e.subject) ?? '',
    start: new Date(s).toISOString(), end: new Date(end).toISOString(), attendees,
    url: null, conference: text(e.onlineMeeting?.joinUrl) ?? text(e.onlineMeetingUrl), location: text(e.location?.displayName), notes: text(e.body?.content) ?? text(e.bodyPreview),
    me, ...(e.responseStatus?.response === 'declined' ? { declined: true } : {}), ...(organizer.email && !others.length ? { solo: true } : {}),
  }
}

/** one calendar's events overlapping [fromMs, toMs), repeating ones expanded by Graph */
export async function events(fetch: DavFetch, c: MicrosoftConfig, access: string, calendarId: string, fromMs: number, toMs: number, me: string | null) {
  const q = new URLSearchParams({ startDateTime: new Date(fromMs).toISOString(), endDateTime: new Date(toMs).toISOString(), $top: '250',
    $select: 'id,iCalUId,subject,start,end,isAllDay,isCancelled,attendees,organizer,onlineMeeting,onlineMeetingUrl,location,body,bodyPreview,responseStatus' })
  const list = await graphList(fetch, c, access, `${c.graph ?? GRAPH}/me/calendars/${encodeURIComponent(calendarId)}/calendarView?${q}`)
  return list.map((e) => toRawEvent(e, me)).filter((e) => e !== null)
}
