import { ipcMain } from 'electron'
import { randomUUID } from 'node:crypto'
import { isValidWebhookUrl, type WebhookConfig, type WebhookInput, type WebhookPatch } from '../shared/webhooks'
import { loadSettings, updateSettings } from './settings'
import type { StoredWebhook, WebhookDispatcher } from './webhooks'

/** The public face of a stored webhook: never its secret */
export const toConfig = (w: StoredWebhook): WebhookConfig =>
  ({ id: w.id, url: w.url, enabled: w.enabled, hasSecret: !!w.secret, lastStatus: w.lastStatus, lastError: w.lastError, lastAt: w.lastAt })

const BAD_URL = { error: 'The address must start with http:// or https://' }

/** Settings → Connections' webhooks. `seal` keeps a secret in settings; the dispatcher opens it when signing. */
export function hookWebhooks(d: { settingsFile: string; seal: (plain: string) => string; open?: (sealed: string) => string; fetchImpl?: unknown; dispatcher: Pick<WebhookDispatcher, 'test'> }) {
  const all = () => loadSettings(d.settingsFile).webhooks ?? []
  const save = (list: StoredWebhook[]) => { updateSettings(d.settingsFile, { webhooks: list }) }
  const text = (v: unknown) => (typeof v === 'string' ? v.trim() : '')

  ipcMain.handle('webhooks:list', () => all().map(toConfig))
  ipcMain.handle('webhooks:add', (_e, raw: unknown) => {
    const input = (raw && typeof raw === 'object' ? raw : {}) as Partial<WebhookInput>
    const url = text(input.url)
    if (!isValidWebhookUrl(url)) return BAD_URL
    const secret = text(input.secret).slice(0, 1024)
    const w: StoredWebhook = { id: randomUUID(), url, enabled: input.enabled !== false, ...(secret ? { secret: d.seal(secret) } : {}) }
    save([...all(), w])
    return toConfig(w)
  })
  ipcMain.handle('webhooks:update', (_e, id: unknown, raw: unknown) => {
    const list = all(), i = typeof id === 'string' ? list.findIndex((w) => w.id === id) : -1
    if (i < 0) return null
    const patch = (raw && typeof raw === 'object' ? raw : {}) as Partial<WebhookPatch>
    const next = { ...list[i] }
    if (patch.url !== undefined) {
      const url = text(patch.url)
      if (!isValidWebhookUrl(url)) return BAD_URL
      next.url = url
    }
    if (typeof patch.enabled === 'boolean') next.enabled = patch.enabled
    // an empty secret removes it
    if (patch.secret !== undefined) { const s = text(patch.secret).slice(0, 1024); if (s) next.secret = d.seal(s); else delete next.secret }
    list[i] = next
    save(list)
    return toConfig(next)
  })
  ipcMain.handle('webhooks:remove', (_e, id: unknown) => {
    const list = all(), rest = list.filter((w) => w.id !== id)
    if (rest.length === list.length) return false
    save(rest)
    return true
  })
  ipcMain.handle('webhooks:test', async (_e, id: unknown) => {
    const w = all().find((x) => x.id === id)
    return w ? d.dispatcher.test(w) : { ok: false, error: 'No such webhook' }
  })
}

/** Writes a delivery's outcome into the webhook it was for: pass as createWebhookDispatcher's `report` */
export function recordWebhookResult(settingsFile: string) {
  return (id: string, r: { ok: boolean; error?: string }, at: number) => {
    const list = loadSettings(settingsFile).webhooks ?? []
    if (!list.some((w) => w.id === id)) return
    updateSettings(settingsFile, { webhooks: list.map((w) => (w.id === id ? { ...w, lastStatus: r.ok ? 'ok' as const : 'error' as const, lastError: r.ok ? undefined : r.error, lastAt: at } : w)) })
  }
}
