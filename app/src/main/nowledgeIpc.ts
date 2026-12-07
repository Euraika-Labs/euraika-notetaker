import { ipcMain, net, type BrowserWindow } from 'electron'
import { homedir } from 'node:os'
import { join } from 'node:path'
import { createNowledgeSync, nowledgeTarget } from './nowledge'
import { loadSettings, updateSettings } from './settings'
import type { NowledgeState } from '../shared/types'

/** Settings → Backup's "Keep meetings in Nowledge Mem": on or off; where to is Nowledge Mem's own client config */
export function hookNowledge(d: { settingsFile: string; indexFile: string; store: Parameters<typeof createNowledgeSync>[0]['store']
  window: () => BrowserWindow | undefined; busy: (id: string) => boolean; everyMs?: number }) {
  const settings = () => loadSettings(d.settingsFile)
  const on = () => !!settings().nowledge
  const configFile = process.env.EURAIKA_NOTETAKER_NOWLEDGE_CONFIG ?? join(homedir(), '.nowledge-mem', 'config.json')
  const send = (channel: string, payload: unknown) => { const w = d.window(); if (w && !w.isDestroyed()) w.webContents.send(channel, payload) }
  const sync = createNowledgeSync({ store: d.store, indexFile: d.indexFile, on, busy: d.busy, homeSpace: () => settings().nowledgeSpace ?? '',
    target: () => nowledgeTarget(configFile),
    // Chromium's network stack: trusts the certificates the system trusts, like a Nowledge server's own CA
    fetch: (url, init) => net.fetch(url, init),
    status: () => send('nowledge:state', state()) })
  const state = (): NowledgeState => {
    const s = settings()
    return { on: !!s.nowledge, failed: !!s.nowledge && sync.status().failed, space: s.nowledgeSpace ?? '', offerEarlier: !!s.nowledge && !s.nowledgeAsked }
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
  ipcMain.handle('nowledge:earlier', async (_e, value: unknown) => {
    updateSettings(d.settingsFile, { nowledgeAsked: true })
    if (value !== true) return { sent: 0, failed: false }
    return sync.sendEarlier((done, total) => send('nowledge:progress', { done, total }))
  })

  const timer = setInterval(() => { sync.tick().catch((e) => console.error('nowledge: tick failed', e)) }, d.everyMs ?? 2000)
  timer.unref?.()
  return { stop: () => clearInterval(timer) }
}
