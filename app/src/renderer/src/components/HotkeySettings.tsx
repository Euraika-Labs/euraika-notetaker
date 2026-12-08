import { useEffect, useState } from 'react'
import { HOTKEY_ACTIONS, type HotkeyAction, type HotkeysConfig } from '../../../shared/hotkeys'
import { t } from '../../../shared/i18n'

const LABEL: Record<HotkeyAction, () => string> = {
  toggleRecording: () => t('Start or stop recording'),
  togglePause: () => t('Pause or resume'),
  toggleMute: () => t('Mute microphone'),
  bookmark: () => t('Add bookmark'),
}

/** Electron accelerator from a key press, e.g. CommandOrControl+Shift+B; undefined while only modifiers are held. */
export function acceleratorOf(e: { key: string; metaKey: boolean; ctrlKey: boolean; altKey: boolean; shiftKey: boolean }): string | undefined {
  if (['Meta', 'Control', 'Alt', 'Shift'].includes(e.key)) return undefined
  if (!e.metaKey && !e.ctrlKey && !e.altKey) return undefined // a global shortcut without a modifier would swallow normal typing
  const key = e.key === ' ' ? 'Space' : e.key.length === 1 ? e.key.toUpperCase() : e.key.replace(/^Arrow/, '')
  return [e.metaKey || e.ctrlKey ? 'CommandOrControl' : '', e.altKey ? 'Alt' : '', e.shiftKey ? 'Shift' : '', key].filter(Boolean).join('+')
}

export function HotkeySettings() {
  const [cfg, setCfg] = useState<HotkeysConfig>({})
  const [failed, setFailed] = useState<string[]>([])
  useEffect(() => { void window.notetaker.hotkeys.get().then(setCfg).catch(() => undefined) }, [])
  const save = (next: HotkeysConfig) => {
    setCfg(next)
    void window.notetaker.hotkeys.set(next).then((r) => { setCfg(r.config); setFailed(r.failed ?? []) }).catch(() => undefined)
  }
  return <div data-testid="hotkey-settings" className="settings-row">
    <div className="settings-row-copy">
      <span className="settings-label">{t('Global shortcuts')}</span>
      <p className="settings-description">{t('Work from any app. Click a field and press the keys.')}</p>
    </div>
    {HOTKEY_ACTIONS.map((a) => <div key={a} className="hotkey-row">
      <label htmlFor={`hotkey-${a}`}>{LABEL[a]()}</label>
      <input id={`hotkey-${a}`} data-testid={`hotkey-input-${a}`} readOnly value={cfg[a] ?? ''} placeholder={t('Not set')} aria-invalid={failed.includes(a)}
        onKeyDown={(e) => { if (e.key === 'Tab') return; e.preventDefault(); const acc = acceleratorOf(e); if (acc) save({ ...cfg, [a]: acc }) }} />
      <button data-testid={`hotkey-clear-${a}`} className="workspace-button" disabled={!cfg[a]} onClick={() => { const { [a]: _gone, ...rest } = cfg; save(rest) }}>{t('Clear')}</button>
      {failed.includes(a) && <span role="alert" className="settings-description">{t('That shortcut is already taken.')}</span>}
    </div>)}
  </div>
}
