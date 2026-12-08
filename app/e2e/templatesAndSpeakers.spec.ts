import { _electron as electron, expect, test, type ElectronApplication } from '@playwright/test'
import { mkdtempSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { openFromCorner } from './cornerNavigation'

const main = join(import.meta.dirname, '../out/main/index.js')
const fake = <T>(app: ElectronApplication, fn: string, arg?: unknown): Promise<T> =>
  app.evaluate((_e, [fn, arg]) => (globalThis as unknown as Record<string, Record<string, (a?: unknown) => unknown>>).__fake__[fn as string](arg), [fn, arg] as const) as Promise<T>

test('a custom summary template persists and is offered when regenerating; a speaker is renamed inline', async () => {
  const profile = mkdtempSync(join(tmpdir(), 'euraika-notetaker-templates-'))
  const launch = () => electron.launch({ args: [main], env: { ...process.env, EURAIKA_NOTETAKER_FAKE: '1', EURAIKA_NOTETAKER_USER_DATA: profile } })
  let app = await launch()
  try {
    let page = await app.firstWindow()
    await expect(page.getByTestId('home')).toBeVisible()
    const [pricing] = await fake<string[]>(app, 'chatMeetings')

    await openFromCorner(page, 'settings-open', 'recording')
    const settings = page.getByTestId('template-settings')
    await settings.getByTestId('template-add').click()
    await settings.getByTestId('template-name-input').fill('Client recap')
    await settings.getByTestId('template-prompt-input').fill('Summarize for the client in three bullets.')
    await settings.getByTestId('template-save').click()
    await expect(settings.getByTestId('template-row').filter({ hasText: 'Client recap' })).toHaveCount(1)

    // it survives a restart
    await app.close()
    app = await launch()
    page = await app.firstWindow()
    await expect(page.getByTestId('home')).toBeVisible()
    await openFromCorner(page, 'settings-open', 'recording')
    await expect(page.getByTestId('template-row').filter({ hasText: 'Client recap' })).toHaveCount(1)

    await page.evaluate((id) => window.notetaker.nav.go(`/note/${id}`), pricing)
    await page.getByTestId('note-transcript-toggle').click()
    const who = page.getByTestId('transcript-turn').filter({ hasText: 'Twenty dollars a seat' }).getByTestId('transcript-who')
    await expect(who).toHaveText('Tarun Shah')
    await who.getByTestId('speaker-rename-trigger').click()
    await page.getByTestId('speaker-rename-input').fill('Tarun S.')
    await page.getByTestId('speaker-rename-save').click()
    await expect(page.getByTestId('transcript-turn').filter({ hasText: 'Twenty dollars a seat' }).getByTestId('transcript-who')).toHaveText('Tarun S.')

    await page.getByRole('tab', { name: 'Summary', exact: true }).click()
    await page.getByTestId('note-menu-button').click()
    await page.getByTestId('note-write-again').click()
    const select = page.getByTestId('note-regenerate-template')
    await expect(select).toBeVisible()
    await expect(select.locator('option', { hasText: 'Client recap' })).toHaveCount(1)
  } finally { await app.close() }
})
