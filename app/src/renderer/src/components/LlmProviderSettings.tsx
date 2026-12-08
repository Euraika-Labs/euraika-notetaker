import { useEffect, useState } from 'react'
import { language, t } from '../../../shared/i18n'
import type {
  LlmProviderConfig,
  LlmProviderKind,
  LocalModelCatalogEntry,
} from '../../../shared/llmProvider'
import { Check, ChevronDown } from './Icons'
import { LoadingContent } from './LoadingContent'

function formatSize(bytes?: number): string {
  if (!bytes || bytes <= 0) return ''
  const unit = bytes >= 1e9 ? 'gigabyte' : 'megabyte'
  const divisor = bytes >= 1e9 ? 1e9 : 1e6
  return new Intl.NumberFormat(language(), {
    style: 'unit',
    unit,
    unitDisplay: 'short',
    maximumFractionDigits: 1,
  }).format(bytes / divisor)
}

export function LlmProviderSettings() {
  const [config, setConfig] = useState<LlmProviderConfig>()
  const [catalog, setCatalog] = useState<LocalModelCatalogEntry[]>([])
  const [kind, setKind] = useState<LlmProviderKind>('local')
  const [localModelId, setLocalModelId] = useState('')
  const [baseUrl, setBaseUrl] = useState('')
  const [apiKey, setApiKey] = useState('')
  const [clearKey, setClearKey] = useState(false)
  const [model, setModel] = useState('')
  const [remoteModels, setRemoteModels] = useState<string[]>([])
  const [fetchingModels, setFetchingModels] = useState(false)
  const [testing, setTesting] = useState(false)
  const [saving, setSaving] = useState(false)
  const [status, setStatus] = useState<{ ok: boolean; text: string } | null>(null)

  useEffect(() => {
    let active = true
    void Promise.all([
      window.notetaker.llm.getConfig(),
      window.notetaker.llm.listLocalCatalog(),
    ]).then(([cfg, entries]) => {
      if (!active) return
      setConfig(cfg)
      setKind(cfg.kind)
      setLocalModelId(cfg.localModelId ?? '')
      setBaseUrl(cfg.baseUrl ?? '')
      setModel(cfg.model ?? '')
      setCatalog(entries)
    }).catch(() => {
      if (active) setStatus({ ok: false, text: t("Couldn't load AI provider settings.") })
    })
    return () => { active = false }
  }, [])

  const applyConfig = async (nextKind: LlmProviderKind, overrides?: { localModelId?: string }) => {
    setSaving(true)
    setStatus(null)
    try {
      const nextLocal = overrides?.localModelId ?? localModelId
      const payload =
        nextKind === 'local'
          ? {
              kind: 'local' as const,
              localModelId: nextLocal,
            }
          : {
              kind: 'openai-compat' as const,
              baseUrl: baseUrl.trim(),
              model: model.trim(),
              apiKey: clearKey ? '' : apiKey.trim() ? apiKey.trim() : undefined,
            }
      const saved = await window.notetaker.llm.setConfig(payload)
      setConfig(saved)
      setKind(saved.kind)
      setLocalModelId(saved.localModelId ?? '')
      setBaseUrl(saved.baseUrl ?? '')
      setModel(saved.model ?? '')
      setApiKey('')
      setClearKey(false)
      setStatus({ ok: true, text: t('Saved.') })
    } catch (err) {
      setStatus({
        ok: false,
        text: err instanceof Error && err.message ? err.message : t("Couldn't save your changes."),
      })
    } finally {
      setSaving(false)
    }
  }

  const handleKindChange = (next: LlmProviderKind) => {
    setKind(next)
    setStatus(null)
    if (next === 'local' && config?.kind !== 'local') {
      void applyConfig('local')
    }
  }

  const handleLocalModelChange = (nextId: string) => {
    setLocalModelId(nextId)
    void applyConfig('local', { localModelId: nextId })
  }

  const handleFetchModels = async () => {
    setFetchingModels(true)
    setStatus(null)
    try {
      const res = await window.notetaker.llm.listRemoteModels({
        kind: 'openai-compat',
        baseUrl: baseUrl.trim(),
        apiKey: clearKey ? '' : apiKey.trim() ? apiKey.trim() : undefined,
      })
      if (!res.ok) {
        setStatus({ ok: false, text: res.error })
        return
      }
      setRemoteModels(res.models)
      if (!model.trim() && res.models[0]) setModel(res.models[0])
      setStatus({
        ok: true,
        text: res.models.length
          ? t('Found {count} models.', { count: res.models.length })
          : t('Connected, but the server reported no models.'),
      })
    } catch {
      setStatus({ ok: false, text: t("Couldn't fetch models from the server.") })
    } finally {
      setFetchingModels(false)
    }
  }

  const handleTest = async () => {
    setTesting(true)
    setStatus(null)
    try {
      const res = await window.notetaker.llm.test({
        kind: 'openai-compat',
        baseUrl: baseUrl.trim(),
        model: model.trim() || undefined,
        apiKey: clearKey ? '' : apiKey.trim() ? apiKey.trim() : undefined,
      })
      if (!res.ok) {
        setStatus({ ok: false, text: res.error ?? t("Couldn't reach the server.") })
        return
      }
      const latency = res.latencyMs !== undefined ? ` (${res.latencyMs} ms)` : ''
      const name = res.model ? ` · ${res.model}` : ''
      setStatus({ ok: true, text: `${t('Connected')}${name}${latency}` })
    } catch {
      setStatus({ ok: false, text: t("Couldn't reach the server.") })
    } finally {
      setTesting(false)
    }
  }

  const busy = saving || testing || fetchingModels

  return (
    <section aria-labelledby="llm-provider-heading" data-testid="llm-provider-settings" className="mt-4">
      <h2 id="llm-provider-heading" className="settings-section-heading">{t('Notes & Ask AI')}</h2>
      <LoadingContent pending={!config} testId="llm-provider-loading">
        <div className="settings-group">
          <div className="settings-row">
            <div className="settings-row-copy">
              <label htmlFor="llm-provider-select" className="settings-label">{t('AI provider')}</label>
              <p className="settings-description">
                {t('Use the built-in local model on this computer or connect to an OpenAI-compatible server on your network.')}
              </p>
            </div>
            <span className="settings-select-wrap">
              <select
                id="llm-provider-select"
                data-testid="llm-provider-select"
                className="settings-select"
                value={kind}
                disabled={busy}
                onChange={(e) => handleKindChange(e.target.value as LlmProviderKind)}
              >
                <option value="local">{t('Local (built-in)')}</option>
                <option value="openai-compat">{t('External / LAN server (Ollama, LM Studio, OpenAI-compatible)')}</option>
              </select>
              <ChevronDown size={14} aria-hidden="true" />
            </span>
          </div>

          {kind === 'local' ? (
            <div className="settings-row">
              <div className="settings-row-copy">
                <label htmlFor="llm-local-model" className="settings-label">{t('Preferred local model')}</label>
                <p className="settings-description">
                  {t('Auto picks the best model for your hardware. You can also pick a specific catalog model.')}
                </p>
              </div>
              <span className="settings-select-wrap">
                <select
                  id="llm-local-model"
                  data-testid="llm-local-model-select"
                  className="settings-select"
                  value={localModelId}
                  disabled={busy}
                  onChange={(e) => handleLocalModelChange(e.target.value)}
                >
                  <option value="">{t('Auto (recommended)')}</option>
                  {catalog.map((entry) => {
                    const size = formatSize(entry.sizeBytes)
                    const suffix = [size, entry.installed ? t('Installed') : ''].filter(Boolean).join(' · ')
                    return (
                      <option key={entry.id} value={entry.id}>
                        {suffix ? `${entry.name} (${suffix})` : entry.name}
                      </option>
                    )
                  })}
                </select>
                <ChevronDown size={14} aria-hidden="true" />
              </span>
            </div>
          ) : (
            <form
              className="settings-row flex-col items-stretch gap-3"
              onSubmit={(e) => {
                e.preventDefault()
                void applyConfig('openai-compat')
              }}
            >
              <div className="flex flex-col gap-1">
                <label htmlFor="llm-base-url" className="settings-label">{t('Base URL')}</label>
                <input
                  id="llm-base-url"
                  data-testid="llm-base-url"
                  type="url"
                  dir="ltr"
                  spellCheck={false}
                  autoComplete="off"
                  placeholder="http://localhost:11434/v1"
                  value={baseUrl}
                  onChange={(e) => { setBaseUrl(e.target.value); setStatus(null) }}
                  className="settings-name-field w-full"
                />
                <p className="settings-description">
                  {t('Examples: http://localhost:11434/v1 (Ollama), http://localhost:1234/v1 (LM Studio), or http://host:8080/v1 (llama-server).')}
                </p>
              </div>

              <div className="flex flex-col gap-1">
                <label htmlFor="llm-api-key" className="settings-label">{t('API key (optional)')}</label>
                <div className="flex flex-wrap items-center gap-2">
                  <input
                    id="llm-api-key"
                    data-testid="llm-api-key"
                    type="password"
                    autoComplete="off"
                    placeholder={config?.hasKey && !clearKey ? '••••••••' : t('Optional bearer token')}
                    value={apiKey}
                    onChange={(e) => { setApiKey(e.target.value); setClearKey(false); setStatus(null) }}
                    className="settings-name-field min-w-0 flex-1"
                  />
                  {config?.hasKey && !clearKey && (
                    <button
                      type="button"
                      className="ghost-btn settings-action"
                      disabled={busy}
                      onClick={() => { setApiKey(''); setClearKey(true); setStatus(null) }}
                    >
                      {t('Clear key')}
                    </button>
                  )}
                </div>
              </div>

              <div className="flex flex-col gap-1">
                <label htmlFor="llm-model-input" className="settings-label">{t('Model')}</label>
                <div className="flex flex-wrap items-center gap-2">
                  <input
                    id="llm-model-input"
                    data-testid="llm-model-input"
                    list="llm-remote-models-list"
                    dir="ltr"
                    spellCheck={false}
                    autoComplete="off"
                    placeholder="llama3.2"
                    value={model}
                    onChange={(e) => { setModel(e.target.value); setStatus(null) }}
                    className="settings-name-field min-w-0 flex-1"
                  />
                  <datalist id="llm-remote-models-list">
                    {remoteModels.map((m) => <option key={m} value={m} />)}
                  </datalist>
                  <button
                    type="button"
                    data-testid="llm-fetch-models-btn"
                    className="workspace-button settings-action"
                    disabled={busy || !baseUrl.trim()}
                    onClick={() => void handleFetchModels()}
                  >
                    {fetchingModels ? t('Fetching…') : t('Fetch models')}
                  </button>
                </div>
              </div>

              <div className="flex flex-wrap items-center gap-2">
                <button
                  type="button"
                  data-testid="llm-test-btn"
                  className="workspace-button settings-action"
                  disabled={busy || !baseUrl.trim()}
                  onClick={() => void handleTest()}
                >
                  {testing ? t('Testing…') : t('Test connection')}
                </button>
                <button
                  type="submit"
                  data-testid="llm-save-btn"
                  className="workspace-button settings-action primary"
                  disabled={busy || !baseUrl.trim() || !model.trim()}
                >
                  {saving ? t('Saving…') : t('Save')}
                </button>
              </div>
            </form>
          )}

          {status && (
            <div className="settings-row settings-row-inline">
              <p
                data-testid="llm-test-status"
                data-state={status.ok ? 'ok' : 'error'}
                role="status"
                className={`settings-description flex items-center gap-1.5 ${status.ok ? '' : 'text-danger'}`}
              >
                {status.ok && <Check size={14} aria-hidden="true" />}
                <span>{status.text}</span>
              </p>
            </div>
          )}
        </div>
      </LoadingContent>
    </section>
  )
}
