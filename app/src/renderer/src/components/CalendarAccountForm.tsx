import { useEffect, useRef, useState, type FormEvent } from 'react'
import { LoaderCircle } from './Icons'
import type { CalendarAccountError } from '../../../shared/types'
import { t } from '../../../shared/i18n'

/**
 * Signing into a CalDAV calendar account (Infomaniak, iCloud, Nextcloud, Fastmail…): the server, the username and an
 * app password. The main process finds the account's calendars; the password is never shown or sent back again.
 */

const ERRORS: Record<CalendarAccountError, () => string> = {
  'bad-url': () => t('Enter the server address, starting with https://.'),
  'unreachable': () => t("Euraika-Notetaker couldn't reach that server. Check your connection and the address."),
  'auth': () => t('The username or password is wrong.'),
  'not-dav': () => t("That server doesn't offer CalDAV calendars."),
  'no-calendars': () => t('No calendars found on that account.'),
  'no-keychain': () => t("This computer has no keychain to keep the password safe, so it can't be saved."),
  'denied': () => t("Microsoft didn't allow access. Your organization's IT admin may need to approve Euraika-Notetaker first."),
  'cancelled': () => t('Signing in was cancelled.'),
}
export const accountErrorText = (e: CalendarAccountError) => ERRORS[e]()

export function CalendarAccountForm({ onConnected, onCancel, onBusyChange, autoFocus }: {
  onConnected(name: string): void; onCancel?(): void; onBusyChange?(busy: boolean): void; autoFocus?: boolean
}) {
  const [server, setServer] = useState('')
  const [user, setUser] = useState('')
  const [password, setPassword] = useState('')
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<CalendarAccountError | null>(null)
  const first = useRef<HTMLInputElement>(null)
  useEffect(() => { if (autoFocus) first.current?.focus({ preventScroll: true }) }, [autoFocus])
  const ready = !!server.trim() && !!user.trim() && !!password
  const submit = async (e: FormEvent) => {
    e.preventDefault()
    if (busy || !ready) return
    setBusy(true); onBusyChange?.(true); setError(null)
    try {
      const got = await window.notetaker.calendar.addAccount({ server, user, password })
      if (got.ok) { setServer(''); setUser(''); setPassword(''); onConnected(got.name) } else setError(got.error)
    } catch { setError('unreachable') } finally { setBusy(false); onBusyChange?.(false) }
  }
  return <form data-testid="calendar-account-form" className="flex flex-col gap-2" onSubmit={submit}>
    <p className="settings-description">{t('Infomaniak: server sync.infomaniak.com, and the username (like AB12345) shown at config.infomaniak.com.')}</p>
    <input ref={first} data-testid="calendar-account-server" className="calendar-link-input" aria-label={t('Server')} placeholder="https://sync.infomaniak.com"
      autoComplete="url" spellCheck={false} value={server} disabled={busy} onChange={(e) => { setServer(e.target.value); setError(null) }} />
    <input data-testid="calendar-account-user" className="calendar-link-input" aria-label={t('Username')} placeholder={t('Username')}
      autoComplete="username" spellCheck={false} value={user} disabled={busy} onChange={(e) => { setUser(e.target.value); setError(null) }} />
    <input data-testid="calendar-account-password" className="calendar-link-input" type="password" aria-label={t('Password')} placeholder={t('Password')}
      autoComplete="current-password" value={password} disabled={busy} onChange={(e) => { setPassword(e.target.value); setError(null) }} />
    <p className="settings-description">{t('Use an app password if your account has two-step sign-in.')}</p>
    {error && <p role="alert" data-testid="calendar-account-error" className="text-danger">{accountErrorText(error)}</p>}
    <div className="flex justify-end gap-2">
      {onCancel && <button type="button" className="workspace-button" disabled={busy} onClick={onCancel}>{t('Cancel')}</button>}
      <button type="submit" data-testid="calendar-account-connect" className="workspace-button" disabled={busy || !ready}>
        {busy && <LoaderCircle size={14} className="animate-spin" aria-hidden="true" />}{t('Sign in')}
      </button>
    </div>
  </form>
}
