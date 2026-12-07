import { openFromCorner } from './cornerNavigation'
import { _electron as electron, expect, test, type ElectronApplication } from '@playwright/test'
import { createServer, type Server } from 'node:http'
import { mkdtempSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'

const main = join(import.meta.dirname, '../out/main/index.js')
const fake = <T>(app: ElectronApplication, fn: string, arg?: unknown): Promise<T> =>
  app.evaluate((_e, [fn, arg]) => (globalThis as unknown as Record<string, Record<string, (a?: unknown) => unknown>>).__fake__[fn as string](arg), [fn, arg] as const) as Promise<T>

/** a stand-in Nowledge Mem server: remembers each call, knows the Spaces it was asked to make */
async function nowledge() {
  const calls: Array<{ method: string; path: string; auth?: string; body?: any }> = []
  const spaces = [{ id: 'default', name: 'Default' }]
  const server: Server = createServer((req, res) => {
    let raw = ''
    req.on('data', (c) => { raw += c })
    req.on('end', () => {
      const body = raw ? JSON.parse(raw) : undefined
      calls.push({ method: req.method!, path: req.url!, auth: req.headers.authorization, body })
      if (req.url === '/spaces' && req.method === 'POST') spaces.push({ id: body.name.toLowerCase(), name: body.name })
      res.setHeader('content-type', 'application/json')
      res.end(JSON.stringify(req.url === '/spaces' ? { spaces } : { success: true, results: [{ success: true }] }))
    })
  })
  await new Promise<void>((r) => server.listen(0, '127.0.0.1', r))
  const port = (server.address() as { port: number }).port
  return { calls, url: `http://127.0.0.1:${port}`, close: () => new Promise<void>((r, j) => { server.closeAllConnections(); server.close((e) => (e ? j(e) : r())) }) }
}

test('turned on, meetings go to Nowledge Mem with its key: earlier ones on request, in the picked Space or their folder’s; unreachable says so', async () => {
  const server = await nowledge()
  const dir = mkdtempSync(join(tmpdir(), 'euraika-notetaker-nowledge-'))
  const config = join(dir, 'config.json')
  writeFileSync(config, JSON.stringify({ apiUrl: server.url, apiKey: 'nmem_test' }))
  const app = await electron.launch({ args: [main], env: { ...process.env, EURAIKA_NOTETAKER_FAKE: '1', EURAIKA_NOTETAKER_USER_DATA: join(dir, 'profile'), EURAIKA_NOTETAKER_NOWLEDGE_CONFIG: config } })
  try {
    const page = await app.firstWindow()
    await expect(page.getByTestId('home')).toBeVisible()
    // meetings from before it was turned on go only when asked
    const [pricing] = await fake<string[]>(app, 'chatMeetings')
    await openFromCorner(page, 'settings-open', 'connections')
    const toggle = page.getByTestId('nowledge-toggle')
    await expect(toggle).toHaveAttribute('aria-checked', 'false')
    await toggle.click()
    await expect(toggle).toHaveAttribute('aria-checked', 'true')
    await expect(page.getByTestId('nowledge-earlier')).toBeVisible()
    await page.getByTestId('nowledge').screenshot({ path: join(dir, 'nowledge-settings.png') })
    expect(server.calls.filter((c) => c.path === '/threads/import')).toHaveLength(0)
    await page.getByTestId('nowledge-earlier-send').click()
    await expect(page.getByTestId('nowledge-earlier-status')).toHaveText('Earlier meetings sent.')
    const thread = server.calls.find((c) => c.path === '/threads/import' && c.body.thread_id === `euraika-notetaker-${pricing}`)!
    expect(thread.auth).toBe('Bearer nmem_test')
    expect(thread.body).toMatchObject({ title: 'Pricing call', source: 'euraika-notetaker', space_id: 'default', participants: ['Tarun Shah'] })
    expect(thread.body.messages[0].content).toContain('How much would fifty seats be?')
    expect(server.calls.filter((c) => c.path === '/threads/import')).toHaveLength(2)
    expect(server.calls.filter((c) => c.path === '/memories')).toHaveLength(2)

    // a Space for meetings in no folder: made in Nowledge, and both move there
    await page.getByTestId('nowledge-space').fill('Meetings')
    await page.getByTestId('nowledge-space').press('Enter')
    await expect.poll(() => server.calls.filter((c) => c.path === '/threads/import' && c.body.space_id === 'meetings').length, { timeout: 20_000 }).toBe(2)
    expect(server.calls.some((c) => c.method === 'POST' && c.path === '/spaces' && c.body.name === 'Meetings')).toBe(true)

    // filed in a folder: a Space of that name, and the meeting moves there
    await page.evaluate(async (id) => {
      const f = await window.notetaker.folders.create('Sales')
      await window.notetaker.folders.add(f!.id, id)
    }, pricing)
    await expect.poll(() => server.calls.some((c) => c.method === 'POST' && c.path === '/spaces' && c.body.name === 'Sales'), { timeout: 20_000 }).toBe(true)
    await expect.poll(() => server.calls.filter((c) => c.path === '/threads/import' && c.body.space_id === 'sales').length, { timeout: 20_000 }).toBe(1)

    // the person names another server with its key: it answers the test, and everything is offered again for it
    const other = await nowledge()
    try {
      await expect(page.getByTestId('nowledge-server-auto')).toContainText(server.url)
      await page.getByTestId('nowledge-server-choice').selectOption('own')
      await page.getByTestId('nowledge-url').fill('ftp://nope')
      await page.getByTestId('nowledge-save').click()
      await expect(page.getByTestId('nowledge-said')).toHaveText('Enter an address that starts with http:// or https://.')
      await page.getByTestId('nowledge-url').fill(other.url + '/')
      await page.getByTestId('nowledge-key').fill('nmem_other')
      await page.getByTestId('nowledge-save').click()
      await expect(page.getByTestId('nowledge-earlier')).toBeVisible()
      await page.getByTestId('nowledge-test').click()
      await expect(page.getByTestId('nowledge-said')).toHaveText(`Connected to ${other.url}.`)
      expect(other.calls.find((c) => c.path === '/health')?.auth).toBe('Bearer nmem_other')
      await page.getByTestId('nowledge-earlier-send').click()
      await expect(page.getByTestId('nowledge-earlier-status')).toHaveText('Earlier meetings sent.')
      expect(other.calls.filter((c) => c.path === '/threads/import')).toHaveLength(2)
      // back to the Nowledge Mem app's server
      await page.getByTestId('nowledge-server-choice').selectOption('auto')
      await expect(page.getByTestId('nowledge-server-auto')).toContainText(server.url)
    } finally { await other.close().catch(() => {}) }

    // Nowledge goes away: the person is told, and nothing is lost
    await server.close()
    await fake(app, 'chatMeetings')
    await expect(page.getByTestId('nowledge-failed')).toBeVisible({ timeout: 20_000 })
  } finally {
    await app.close()
    await server.close().catch(() => {})
  }
  console.log('settings screenshot:', join(dir, 'nowledge-settings.png'))
})
