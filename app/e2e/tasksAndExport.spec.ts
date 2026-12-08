import { _electron as electron, expect, test, type ElectronApplication } from '@playwright/test'
import { existsSync, mkdtempSync, readFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'

import { revealSidebar } from './cornerNavigation'

const main = join(import.meta.dirname, '../out/main/index.js')
const fake = <T>(app: ElectronApplication, fn: string, arg?: unknown): Promise<T> =>
  app.evaluate((_e, [fn, arg]) => (globalThis as unknown as Record<string, Record<string, (a?: unknown) => unknown>>).__fake__[fn as string](arg), [fn, arg] as const) as Promise<T>

test('Next steps become tasks that can be completed and filtered', async () => {
  const app = await electron.launch({ args: [main], env: { ...process.env, EURAIKA_NOTETAKER_FAKE: '1', EURAIKA_NOTETAKER_USER_DATA: mkdtempSync(join(tmpdir(), 'euraika-notetaker-tasks-')) } })
  try {
    const page = await app.firstWindow()
    await expect(page.getByTestId('home')).toBeVisible()
    await fake<string[]>(app, 'chatMeetings')
    await revealSidebar(page)
    await page.getByTestId('nav-tasks').click()
    await expect(page.getByTestId('tasks-screen')).toBeVisible()
    const quote = page.getByTestId('task-row').filter({ hasText: 'Send Tarun the signed quote' })
    await expect(quote).toHaveCount(1)
    await expect(page.getByTestId('task-row').filter({ hasText: 'Write the release notes' })).toHaveCount(1)

    await quote.getByTestId('task-checkbox').click()
    await expect(quote).toHaveCount(0)
    await page.getByTestId('tasks-filter-done').click()
    await expect(page.getByTestId('task-row')).toHaveCount(1)
    await expect(page.getByTestId('task-row')).toContainText('Send Tarun the signed quote')
    await page.getByTestId('tasks-filter-open').click()
    await expect(quote).toHaveCount(0)
    await expect(page.getByTestId('task-row').filter({ hasText: 'Write the release notes' })).toHaveCount(1)
    await page.getByTestId('tasks-filter-all').click()
    await expect(page.getByTestId('task-row')).toHaveCount(2)
  } finally { await app.close() }
})

test('the Share menu offers PDF, SRT, VTT, recording and email, and saves SRT and PDF', async () => {
  const dir = mkdtempSync(join(tmpdir(), 'euraika-notetaker-export-'))
  const file = join(dir, 'out.file')
  const app = await electron.launch({ args: [main], env: { ...process.env, EURAIKA_NOTETAKER_FAKE: '1', EURAIKA_NOTETAKER_USER_DATA: join(dir, 'profile'), EURAIKA_NOTETAKER_EXPORT_PATH: file } })
  try {
    const page = await app.firstWindow()
    await expect(page.getByTestId('home')).toBeVisible()
    const [pricing] = await fake<string[]>(app, 'chatMeetings')
    await page.evaluate((id) => window.notetaker.nav.go(`/note/${id}`), pricing)
    const menu = page.getByTestId('share-menu')
    const open = async () => { await page.getByTestId('share-button').click(); await expect(menu).toBeVisible() }

    await open()
    for (const id of ['share-export-pdf', 'share-export-srt', 'share-export-vtt', 'share-export-audio', 'share-email-draft']) await expect(menu.getByTestId(id)).toBeVisible()

    await menu.getByTestId('share-export-srt').click()
    await expect(page.getByTestId('share-said')).toHaveText('Saved')
    expect(readFileSync(file, 'utf8')).toContain('Twenty dollars a seat, billed yearly.')
    expect(readFileSync(file, 'utf8')).toContain('-->')

    await open()
    await menu.getByTestId('share-export-pdf').click()
    await expect.poll(() => existsSync(file) && readFileSync(file).subarray(0, 5).toString()).toBe('%PDF-')
  } finally { await app.close() }
})
