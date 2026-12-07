import { ipcMain, net, safeStorage, type BrowserWindow } from 'electron'
import { homedir } from 'node:os'
import { join } from 'node:path'
import { createNowledgeSync, nowledgeTarget } from './nowledge'
import { loadSettings, updateSettings } from './settings'
import type { NowledgeState } from '../shared/types'
import { t } from '../shared/i18n'

/**
 * Settings → Connections' "Keep meetings in Nowledge Mem". The server is Nowledge Mem's own client config unless the
 * person names another; that one's key is sealed with the system's keychain (safeStorage), as Granola's is.
 */
export function hookNowledge(d: { settingsFile: string; indexFile: string; store: Parameters<typeof createNowledgeSync>[0]['store']
  window: () => BrowserWindow | undefined; busy: (id: string) => boolean; everyMs?: number }) {
  const settings = () => loadSettings(d.settingsFile)
  const on = () => !!settings().nowledge
  const configFile = process.env.EURAIKA_NOTETAKER_NOWLEDGE_CONFIG ?? join(homedir(), '.nowledge-mem', 'config.json')
  const send = (channel: string, payload: unknown) => { const w = d.window(); if (w && !w.isDestroyed()) w.webContents.send(channel, payload) }
  const sealable = () => safeStorage.isEncryptionAvailable() && !(process.platform === 'linux' && safeStorage.getSelectedStorageBackend() === 'basic_text')
  const unseal = (v: string) => { try { return sealable() ? safeStorage.decryptString(Buffer.from(v, 'base64')) : undefined } catch { return undefined } }
  /** the person's own server, else the Nowledge Mem app's */
  const target = () => {
    const s = settings()
    return s.nowledgeUrl ? { url: s.nowledgeUrl, key: s.nowledgeKey ? unseal(s.nowledgeKey) : undefined } : nowledgeTarget(configFile)
  }
  const sync = createNowledgeSync({ store: d.store, indexFile: d.indexFile, on, busy: d.busy, homeSpace: () => settings().nowledgeSpace ?? '',
    target,
    // Chromium's network stack: trusts the certificates the system trusts, like a Nowledge server's own CA
    fetch: (url, init) => net.fetch(url, init),
    status: () => send('nowledge:state', state()) })
  const state = (): NowledgeState => {
    const s = settings()
    return { on: !!s.nowledge, failed: !!s.nowledge && sync.status().failed, space: s.nowledgeSpace ?? '', offerEarlier: !!s.nowledge && !s.nowledgeAsked,
      server: target().url, ownServer: !!s.nowledgeUrl, hasKey: !!s.nowledgeKey }
  }

  ipcMain.handle('nowledge:get', state)
  ipcMain.handle('nowledge:set', (_e, value: unknown) => {
    // each time it's turned on, earlier meetings are offered once
    updateSettings(d.settingsFile, value === true ? { nowledge: true, nowledgeAsked: undefined } : { nowledge: undefined })
    if (value === true) sync.start()
    return state()
  })
  ipcMain.handle('nowledge:space', (_e, name: unknown) => {
    const space = typeof name === 'string' ? name.trim().slice(0, 80) : ''
    if (space === (settings().nowledgeSpace ?? '')) return state()
    updateSettings(d.settingsFile, { nowledgeSpace: space || undefined })
    sync.refile()
    return state()
  })
  ipcMain.handle('nowledge:spaces', () => sync.spaces())
  // null: the Nowledge Mem app's server again. key: undefined keeps the saved one, '' removes it
  ipcMain.handle('nowledge:server', (_e, url: unknown, key: unknown): NowledgeState | { error: string } => {
    let next: string | undefined
    if (url !== null) {
      let parsed: URL | undefined
      try { parsed = new URL(String(url).trim()) } catch { /* below */ }
      if (!parsed || !['http:', 'https:'].includes(parsed.protocol) || parsed.username || parsed.password) return { error: t('Enter an address that starts with http:// or https://.') }
      next = parsed.href.replace(/\/+$/, '')
    }
    let sealed = settings().nowledgeKey
    if (next === undefined || key === '') sealed = undefined
    else if (typeof key === 'string' && key.trim()) {
      if (!sealable()) return { error: t("Euraika-Notetaker couldn't open secure storage.") }
      sealed = safeStorage.encryptString(key.trim()).toString('base64')
    }
    const before = target().url
    updateSettings(d.settingsFile, { nowledgeUrl: next, nowledgeKey: sealed })
    // another server has none of the meetings sent so far: they go again when asked
    if (target().url !== before) { sync.forgetSent(); updateSettings(d.settingsFile, { nowledgeAsked: undefined }) }
    return state()
  })
  ipcMain.handle('nowledge:test', () => sync.check())
  ipcMain.handle('nowledge:earlier', async (_e, value: unknown) => {
    updateSettings(d.settingsFile, { nowledgeAsked: true })
    if (value !== true) return { sent: 0, failed: false }
    return sync.sendEarlier((done, total) => send('nowledge:progress', { done, total }))
  })

  const timer = setInterval(() => { sync.tick().catch((e) => console.error('nowledge: tick failed', e)) }, d.everyMs ?? 2000)
  timer.unref?.()
  return { stop: () => clearInterval(timer) }
}
