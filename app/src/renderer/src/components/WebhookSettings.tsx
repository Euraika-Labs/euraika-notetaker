import { useEffect, useState } from 'react'
import { t } from '../../../shared/i18n'
import type { WebhookConfig } from '../../../shared/webhooks'
import { SettingsToggle } from './SettingsToggle'

/** Settings → Connections: addresses that get a POST of each finished meeting (signed when a secret is set) */
export function WebhookSettings() {
  const [list, setList] = useState<WebhookConfig[]>([])
  const [url, setUrl] = useState('')
  const [secret, setSecret] = useState('')
  const [error, setError] = useState('')
  const [tested, setTested] = useState<Record<string, string>>({})
  const reload = () => window.notetaker.webhooks.list().then(setList, () => {})
  useEffect(() => { void reload() }, [])

  const add = async () => {
    setError('')
    const r = await window.notetaker.webhooks.add({ url: url.trim(), secret: secret.trim() || undefined }).catch(() => ({ error: t('Try again') }))
    if ('error' in r) { setError(r.error); return }
    setUrl(''); setSecret(''); void reload()
  }
  const test = async (w: WebhookConfig) => {
    setTested((s) => ({ ...s, [w.id]: t('Sending…') }))
    const r = await window.notetaker.webhooks.test(w.id).catch(() => ({ ok: false, error: t('Try again') }))
    setTested((s) => ({ ...s, [w.id]: r.ok ? t('Delivered') : r.error ?? t('Failed') }))
    void reload()
  }
  const badge = (w: WebhookConfig) => (w.lastStatus === 'ok' ? t('Delivered') : w.lastStatus === 'error' ? w.lastError ?? t('Failed') : t('Not used yet'))

  return (
    <div data-testid="webhook-settings" className="settings-group mt-3">
      <div className="settings-row">
        <div className="settings-row-copy">
          <p className="settings-label">{t('Webhooks')}</p>
          <p className="settings-description">{t('Each finished meeting is sent as JSON to these addresses. With a secret, the body is signed in the X-Euraika-Signature header.')}</p>
        </div>
      </div>
      {list.map((w) => (
        <div key={w.id} className="settings-row" data-testid="webhook-row">
          <div className="settings-row-copy">
            <p className="settings-label break-all">{w.url}</p>
            <p data-testid="webhook-status" data-status={w.lastStatus ?? 'none'} className={`settings-description${w.lastStatus === 'error' ? ' text-danger' : ''}`}>{tested[w.id] ?? badge(w)}</p>
          </div>
          <div className="settings-row-actions">
            <SettingsToggle data-testid="webhook-toggle" role="switch" aria-checked={w.enabled} aria-label={t('Enabled')} className="settings-toggle"
              onClick={() => window.notetaker.webhooks.update(w.id, { enabled: !w.enabled }).then(reload)}><span className="settings-toggle-knob" /></SettingsToggle>
            <button data-testid="webhook-test-btn" className="ghost-btn settings-action" onClick={() => void test(w)}>{t('Test')}</button>
            <button data-testid="webhook-remove-btn" className="ghost-btn settings-action text-danger" onClick={() => void window.notetaker.webhooks.remove(w.id).then(reload)}>{t('Remove')}</button>
          </div>
        </div>
      ))}
      <div className="settings-row settings-row-inline">
        <input data-testid="webhook-url-input" type="url" value={url} spellCheck={false} placeholder="https://example.com/hook" aria-label={t('Webhook address')}
          onChange={(e) => setUrl(e.target.value)} className="settings-name-field" />
        <input data-testid="webhook-secret-input" type="password" value={secret} spellCheck={false} autoComplete="off" placeholder={t('Secret (optional)')} aria-label={t('Secret (optional)')}
          onChange={(e) => setSecret(e.target.value)} className="settings-name-field" />
        <button data-testid="webhook-add-btn" disabled={!url.trim()} className="workspace-button settings-action primary" onClick={() => void add()}>{t('Add')}</button>
      </div>
      {error && <p role="alert" className="settings-description text-danger">{error}</p>}
    </div>
  )
}
