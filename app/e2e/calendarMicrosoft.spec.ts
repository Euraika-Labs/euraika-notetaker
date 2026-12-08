import { openFromCorner } from './cornerNavigation'
import { _electron as electron, expect, test } from '@playwright/test'
import { mkdtempSync, readFileSync } from 'node:fs'
import { createServer, type Server } from 'node:http'
import { tmpdir } from 'node:os'
import { join } from 'node:path'

// Microsoft 365 signed into from Settings: a stand-in for Microsoft's sign-in page and Graph on this computer. Fake mode
// plays the browser, following the sign-in page's redirect back to the app. Not @everywhere: Linux CI has no keychain,
// and the refresh token is only kept with one.
const main = join(import.meta.dirname, '../out/main/index.js')

function serve(): Promise<{ server: Server; base: string }> {
  const start = new Date(Date.now() + 30 * 60_000), end = new Date(start.getTime() + 30 * 60_000)
  const utc = (d: Date) => d.toISOString().replace('Z', '0000')
  const idToken = `x.${Buffer.from(JSON.stringify({ name: 'Bert', preferred_username: 'bert@example.com' })).toString('base64url')}.y`
  const server = createServer((req, res) => {
    const url = new URL(req.url ?? '/', 'http://127.0.0.1')
    const json = (status: number, body: unknown) => { res.writeHead(status, { 'content-type': 'application/json' }); res.end(JSON.stringify(body)) }
    if (url.pathname === '/login/authorize') {
      const back = new URL(url.searchParams.get('redirect_uri')!)
      back.searchParams.set('code', 'the-code'); back.searchParams.set('state', url.searchParams.get('state')!)
      res.writeHead(302, { location: back.toString() }); res.end(); return
    }
    if (url.pathname === '/login/token') return json(200, { access_token: 'access', refresh_token: 'refresh-secret', expires_in: 3600, id_token: idToken })
    if (req.headers.authorization !== 'Bearer access') return json(401, {})
    if (url.pathname === '/graph/me/calendars') return json(200, { value: [{ id: 'cal-1', name: 'Agenda', hexColor: '#0078d4' }] })
    if (url.pathname === '/graph/me/calendars/cal-1/calendarView') return json(200, { value: [{
      id: 'e1', iCalUId: 'teams-sync', subject: 'Teams sync', isAllDay: false, isCancelled: false,
      start: { dateTime: utc(start) }, end: { dateTime: utc(end) }, organizer: { emailAddress: { name: 'Dana Smith', address: 'dana@example.com' } },
      attendees: [{ emailAddress: { name: 'Dana Smith', address: 'dana@example.com' } }, { emailAddress: { name: 'Bert', address: 'bert@example.com' } }],
      onlineMeeting: { joinUrl: 'https://teams.microsoft.com/l/meetup-join/abc' },
    }] })
    json(404, {})
  })
  return new Promise((r) => server.listen(0, '127.0.0.1', () => r({ server, base: `http://127.0.0.1:${(server.address() as { port: number }).port}/` })))
}

test('on win32: Microsoft 365 signs in from Settings, its calendars and events show up, and it can be removed', async () => {
  const { server, base } = await serve()
  const profile = mkdtempSync(join(tmpdir(), 'euraika-notetaker-microsoft-'))
  const app = await electron.launch({ args: [main], env: { ...process.env, EURAIKA_NOTETAKER_FAKE: '1', EURAIKA_NOTETAKER_FAKE_PLATFORM: 'win32',
    EURAIKA_NOTETAKER_USER_DATA: profile, EURAIKA_NOTETAKER_FAKE_MICROSOFT: base } })
  try {
    const page = await app.firstWindow()
    await expect(page.getByTestId('home')).toBeVisible({ timeout: 15_000 })
    await openFromCorner(page, 'settings-open', 'connections')
    const settings = page.getByTestId('calendar-settings')
    await settings.getByTestId('calendar-microsoft-connect').click()
    await expect(settings.getByTestId('calendar-account')).toContainText('bert@example.com')
    await expect(settings.getByTestId('calendar-account')).toContainText('Microsoft 365')
    await expect(settings.getByTestId('calendar-choice').filter({ hasText: 'Agenda' })).toBeVisible()
    // the refresh token is kept, but never as written in the settings file
    expect(readFileSync(join(profile, 'settings.json'), 'utf8')).not.toContain('refresh-secret')
    await page.getByTestId('nav-back').click()
    await expect(page.getByTestId('event').filter({ hasText: 'Teams sync' })).toBeVisible()
    await openFromCorner(page, 'settings-open', 'connections')
    await settings.getByTestId('calendar-account-remove').click()
    await expect(settings.getByTestId('calendar-account')).toHaveCount(0)
  } finally { await app.close(); server.close() }
})
