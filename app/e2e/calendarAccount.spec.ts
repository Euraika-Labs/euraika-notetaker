import { openFromCorner } from './cornerNavigation'
import { _electron as electron, expect, test } from '@playwright/test'
import { mkdtempSync, readFileSync } from 'node:fs'
import { createServer, type Server } from 'node:http'
import { tmpdir } from 'node:os'
import { join } from 'node:path'

// A CalDAV account (Infomaniak, iCloud, Nextcloud…) signed into in Settings: a made-up CalDAV server on this computer
// answers discovery and the event query as SabreDAV does. Not @everywhere: Linux CI has no keychain, and an account's
// password is only kept with one.
const main = join(import.meta.dirname, '../out/main/index.js')
const stamp = (ms: number) => new Date(ms).toISOString().replace(/[-:]/g, '').replace(/\.\d{3}/, '')

function serve(): Promise<{ server: Server; base: string }> {
  const start = Date.now() + 30 * 60_000
  const event = `BEGIN:VCALENDAR\r\nVERSION:2.0\r\nBEGIN:VEVENT\r\nUID:sync@example.com\r\nSUMMARY:Infomaniak sync\r\nDTSTART:${stamp(start)}\r\nDTEND:${stamp(start + 30 * 60_000)}\r\nATTENDEE;CN=Dana Smith:mailto:dana@example.com\r\nDESCRIPTION:https://meet.google.com/abc-defg-hij\r\nEND:VEVENT\r\nEND:VCALENDAR\r\n`
  const ok = 'Basic ' + Buffer.from('AB12345:app-pass').toString('base64')
  const ms = (body: string) => `<?xml version="1.0"?><d:multistatus xmlns:d="DAV:" xmlns:c="urn:ietf:params:xml:ns:caldav">${body}</d:multistatus>`
  const server = createServer((req, res) => {
    if (req.headers.authorization !== ok) { res.writeHead(401); res.end(); return }
    const reply = (body: string) => { res.writeHead(207, { 'content-type': 'application/xml' }); res.end(ms(body)) }
    if (req.url === '/') return reply('<d:response><d:href>/</d:href><d:propstat><d:prop><d:current-user-principal><d:href>/p/AB12345/</d:href></d:current-user-principal></d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>')
    if (req.url === '/p/AB12345/') return reply('<d:response><d:href>/p/AB12345/</d:href><d:propstat><d:prop><c:calendar-home-set><d:href>/c/AB12345/</d:href></c:calendar-home-set></d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>')
    if (req.url === '/c/AB12345/' && req.method === 'PROPFIND') return reply('<d:response><d:href>/c/AB12345/werk/</d:href><d:propstat><d:prop><d:resourcetype><d:collection/><c:calendar/></d:resourcetype><d:displayname>Werk</d:displayname></d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>')
    if (req.url === '/c/AB12345/werk/' && req.method === 'REPORT') return reply(`<d:response><d:href>/c/AB12345/werk/1.ics</d:href><d:propstat><d:prop><c:calendar-data><![CDATA[${event}]]></c:calendar-data></d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>`)
    res.writeHead(404); res.end()
  })
  return new Promise((r) => server.listen(0, '127.0.0.1', () => r({ server, base: `http://127.0.0.1:${(server.address() as { port: number }).port}/` })))
}

test('on win32: a CalDAV account signs in from Settings, its calendars and events show up, and it can be removed', async () => {
  const { server, base } = await serve()
  const profile = mkdtempSync(join(tmpdir(), 'euraika-notetaker-caldav-'))
  const app = await electron.launch({ args: [main], env: { ...process.env, EURAIKA_NOTETAKER_FAKE: '1', EURAIKA_NOTETAKER_FAKE_PLATFORM: 'win32', EURAIKA_NOTETAKER_USER_DATA: profile } })
  try {
    const page = await app.firstWindow()
    await expect(page.getByTestId('home')).toBeVisible({ timeout: 15_000 })
    await openFromCorner(page, 'settings-open', 'connections')
    const settings = page.getByTestId('calendar-settings')
    await settings.getByTestId('calendar-account-add').click()
    const form = settings.getByTestId('calendar-account-form')
    await expect(form.getByTestId('calendar-account-server')).toBeFocused()
    await form.getByTestId('calendar-account-server').fill(base)
    await form.getByTestId('calendar-account-user').fill('AB12345')
    // a wrong password says so, and nothing is connected
    await form.getByTestId('calendar-account-password').fill('wrong')
    await form.getByTestId('calendar-account-connect').click()
    await expect(form.getByTestId('calendar-account-error')).toContainText('username or password is wrong')
    await form.getByTestId('calendar-account-password').fill('app-pass')
    await form.getByTestId('calendar-account-connect').click()
    await expect(settings.getByTestId('calendar-account')).toContainText('AB12345')
    await expect(settings.getByTestId('calendar-choice').filter({ hasText: 'Werk' })).toBeVisible()
    // the password is kept, but never as written in the settings file
    expect(readFileSync(join(profile, 'settings.json'), 'utf8')).not.toContain('app-pass')
    await page.getByTestId('nav-back').click()
    await expect(page.getByTestId('event').filter({ hasText: 'Infomaniak sync' })).toBeVisible()
    await openFromCorner(page, 'settings-open', 'connections')
    await settings.getByTestId('calendar-account-remove').click()
    await expect(settings.getByTestId('calendar-account')).toHaveCount(0)
    await expect(settings.getByTestId('calendar-choice')).toHaveCount(0)
  } finally { await app.close(); server.close() }
})
