import { _electron as electron, expect, test } from '@playwright/test'
import { createServer } from 'node:http'
import { mkdtempSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { openFromCorner } from './cornerNavigation'

const main = join(import.meta.dirname, '../out/main/index.js')

test('an OpenAI-compatible server is tested from Storage, and a webhook test delivers a signed JSON body', async () => {
  const hooks: Array<{ signature?: string; type?: string; body: string }> = []
  const server = createServer((req, res) => {
    let raw = ''
    req.on('data', (c) => { raw += c })
    req.on('end', () => {
      res.setHeader('content-type', 'application/json')
      if (req.method === 'GET' && req.url === '/v1/models') { res.end(JSON.stringify({ data: [{ id: 'fake-model' }] })); return }
      if (req.method === 'POST' && req.url === '/webhook') {
        hooks.push({ signature: req.headers['x-euraika-signature'] as string | undefined, type: req.headers['content-type'], body: raw })
        res.end('{}'); return
      }
      res.statusCode = 404; res.end('{}')
    })
  })
  await new Promise<void>((r) => server.listen(0, '127.0.0.1', r))
  const base = `http://127.0.0.1:${(server.address() as { port: number }).port}`
  const app = await electron.launch({ args: [main], env: { ...process.env, EURAIKA_NOTETAKER_FAKE: '1', EURAIKA_NOTETAKER_USER_DATA: mkdtempSync(join(tmpdir(), 'euraika-notetaker-llm-')) } })
  try {
    const page = await app.firstWindow()
    await expect(page.getByTestId('home')).toBeVisible()

    await openFromCorner(page, 'settings-open', 'storage')
    await page.getByTestId('llm-provider-select').selectOption('openai-compat')
    await page.getByTestId('llm-base-url').fill(`${base}/v1`)
    await page.getByTestId('llm-test-btn').click()
    const status = page.getByTestId('llm-test-status')
    await expect(status).toHaveAttribute('data-state', 'ok')
    await expect(status).toContainText('Connected')

    await page.getByTestId('settings-nav-connections').click()
    const panel = page.getByTestId('webhook-settings')
    await panel.getByTestId('webhook-url-input').fill(`${base}/webhook`)
    await panel.getByTestId('webhook-secret-input').fill('s3cret')
    await panel.getByTestId('webhook-add-btn').click()
    const row = panel.getByTestId('webhook-row')
    await expect(row).toHaveCount(1)
    await row.getByTestId('webhook-test-btn').click()
    await expect(row.getByTestId('webhook-status')).toHaveText('Delivered')

    expect(hooks).toHaveLength(1)
    expect(hooks[0].type).toContain('application/json')
    expect(hooks[0].signature).toBeTruthy()
    expect(JSON.parse(hooks[0].body)).toMatchObject({ event: 'webhook.test' })
  } finally { await app.close(); server.closeAllConnections(); server.close() }
})
