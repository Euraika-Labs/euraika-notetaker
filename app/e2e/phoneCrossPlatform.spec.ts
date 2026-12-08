import { _electron as electron, expect, test } from '@playwright/test'
import { mkdtempSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { openFromCorner } from './cornerNavigation'

test('on Windows the Phone section is there, in neutral words', async () => {
  const app = await electron.launch({ args: [join(import.meta.dirname, '../out/main/index.js')], env: {
    ...process.env, EURAIKA_NOTETAKER_FAKE: '1', EURAIKA_NOTETAKER_USER_DATA: mkdtempSync(join(tmpdir(), 'euraika-notetaker-phone-')),
    EURAIKA_NOTETAKER_FAKE_PLATFORM: 'win32', EURAIKA_NOTETAKER_PHONE: '1', EURAIKA_NOTETAKER_FAKE_COMPANION: '1',
  } })
  try {
    const page = await app.firstWindow()
    await expect(page.getByTestId('home')).toBeVisible()
    await openFromCorner(page, 'settings-open', 'connections')
    const phone = page.getByTestId('phone-settings')
    await expect(phone).toBeVisible()
    await expect(phone.getByRole('heading', { name: 'Phone', exact: true })).toBeVisible()
    await expect(phone.getByTestId('phone-pair')).toHaveText('Pair a phone')
    await expect(phone).not.toContainText('iPhone')
  } finally { await app.close() }
})
