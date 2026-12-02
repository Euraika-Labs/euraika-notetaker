import { _electron as electron, expect, test } from '@playwright/test'
import { existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'

const main = join(import.meta.dirname, '../out/main/index.js')

async function launch(appData: string) {
  const env = { ...process.env, YOGURT_APP_DATA: appData, YOGURT_FAKE: '1', YOGURT_BACKGROUND: '1' } as Record<string, string>
  delete env.YOGURT_USER_DATA
  return electron.launch({ args: [main], env })
}

test('@everywhere a new installation uses the Euraika-Notetaker profile', async () => {
  const appData = mkdtempSync(join(tmpdir(), 'euraika-fresh-profile-'))
  let app
  try {
    app = await launch(appData)
    const page = await app.firstWindow()
    await expect(page.getByTestId('app-shell')).toBeAttached()
    expect(await app.evaluate(({ app }) => app.getPath('userData'))).toBe(join(appData, 'Euraika-Notetaker'))
    expect(existsSync(join(appData, 'Euraika-Notetaker'))).toBe(true)
    expect(existsSync(join(appData, 'Yogurt'))).toBe(false)
  } finally {
    await app?.close()
    rmSync(appData, { recursive: true, force: true })
  }
})

test('@everywhere the first upgrade launch renames an existing Yogurt profile without losing files', async () => {
  const appData = mkdtempSync(join(tmpdir(), 'euraika-upgrade-profile-'))
  const legacy = join(appData, 'Yogurt'), current = join(appData, 'Euraika-Notetaker')
  mkdirSync(legacy)
  writeFileSync(join(legacy, 'migration-marker.txt'), 'existing meetings stay here')
  let app
  try {
    app = await launch(appData)
    const page = await app.firstWindow()
    await expect(page.getByTestId('app-shell')).toBeAttached()
    expect(await app.evaluate(({ app }) => app.getPath('userData'))).toBe(current)
    expect(existsSync(legacy)).toBe(false)
    expect(readFileSync(join(current, 'migration-marker.txt'), 'utf8')).toBe('existing meetings stay here')
  } finally {
    await app?.close()
    rmSync(appData, { recursive: true, force: true })
  }
})
