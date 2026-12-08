import type { Access } from '../../../shared/types'
import { PermissionRow } from './PermissionRow'
import { useCallback, useEffect, useLayoutEffect, useRef, useState, type ReactNode } from 'react'
import { SettingsToggle } from './SettingsToggle'
import { Checkbox } from './Checkbox'
import { ChevronDown, LoaderCircle } from './Icons'
import { Loading } from './Loading'
import { LoadingContent } from './LoadingContent'
import { CalendarLinkForm } from './CalendarLinkForm'
import { accountErrorText, CalendarAccountForm } from './CalendarAccountForm'
import type { CalendarAccountError, CalendarAccountInfo } from '../../../shared/types'
import { moreItems, t } from '../../../shared/i18n'

function CalendarDisclosure({ id, open, children }: { id: string; open: boolean; children: ReactNode }) {
  const inner = useRef<HTMLDivElement>(null)
  const [height, setHeight] = useState<number>()
  useLayoutEffect(() => {
    const element = inner.current!
    const measure = () => setHeight(element.getBoundingClientRect().height)
    measure()
    const observer = new ResizeObserver(measure)
    observer.observe(element)
    return () => observer.disconnect()
  }, [])
  return <div id={id} className="settings-calendar-disclosure" data-open={open} inert={!open || undefined} aria-hidden={!open}
    style={{ height: open ? height ?? 'auto' : 0 }}><div ref={inner}>{children}</div></div>
}

let expanded = false

export function CalendarSettings({ connect = false, access, onAccessChanged }: { connect?: boolean; access?: Access; onAccessChanged?(): void } = {}) {
  // Windows and Linux: calendars are pasted calendar links, connected and removed here (and in the first run)
  const link = !!globalThis.window?.notetaker?.capabilities?.calendarLink
  const [view, setView] = useState<Awaited<ReturnType<typeof window.notetaker.calendar.list>>>()
  const [busy, setBusy] = useState(false)
  const [saving, setSaving] = useState(new Set<string>())
  const pending = useRef(new Set<string>())
  const [error, setError] = useState(false)
  const [open, setOpen] = useState(expanded || link)
  const [form, setForm] = useState<'closed' | 'automatic' | 'requested'>('closed')
  const [accountForm, setAccountForm] = useState(false)
  const [accounts, setAccounts] = useState<CalendarAccountInfo[]>([])
  const [microsoft, setMicrosoft] = useState(false)
  const [msWaiting, setMsWaiting] = useState(false)
  const [msError, setMsError] = useState<CalendarAccountError | null>(null)
  useEffect(() => { void window.notetaker.calendar.microsoftAvailable?.().then(setMicrosoft, () => {}) }, [])
  const signInMicrosoft = async () => {
    setMsWaiting(true); setBusy(true); setMsError(null)
    try {
      const got = await window.notetaker.calendar.addMicrosoft()
      if (!got.ok && got.error !== 'cancelled') setMsError(got.error)
    } catch { setMsError('unreachable') } finally { setMsWaiting(false); setBusy(false); reload() }
  }
  const adding = form !== 'closed'
  const addButton = useRef<HTMLButtonElement>(null), restoreFocus = useRef(false)
  const closeForm = () => { restoreFocus.current = true; setForm('closed') }
  useEffect(() => {
    if (!adding && !busy && restoreFocus.current) { restoreFocus.current = false; addButton.current?.focus({ preventScroll: true }) }
  }, [adding, busy])
  useEffect(() => {
    // Offer the empty-state form without taking focus from navigation or a Settings deep link.
    if (link && view && view.status !== 'error' && !view.calendars.length && !accountForm) setForm(current => current === 'closed' ? 'automatic' : current)
    // an account signed in: the link form offered for an empty list steps aside
    if (view?.calendars.length) setForm(current => current === 'automatic' ? 'closed' : current)
  }, [link, view?.status, view?.calendars.length, accountForm])
  useEffect(() => {
    if (connect) { setOpen(true); setForm('requested') }
  }, [connect])
  const reload = useCallback(() => {
    void window.notetaker.calendar.list().then(setView, () => setView({ status: 'error', calendars: [], hideEventsWithoutCallLink: false }))
    void window.notetaker.calendar.accounts().then(setAccounts, () => {})
  }, [])
  useEffect(() => { reload(); window.addEventListener('focus', reload); return () => window.removeEventListener('focus', reload) }, [reload])
  const choose = async (id: string, enabled: boolean) => {
    if (pending.current.has(id)) return
    const previous = view?.calendars.find(c => c.id === id)?.enabled
    pending.current.add(id); setSaving(new Set(pending.current)); setError(false)
    setView((v) => v && { ...v, calendars: v.calendars.map((c) => c.id === id ? { ...c, enabled } : c) })
    try {
      if (!await window.notetaker.calendar.setEnabled(id, enabled)) throw new Error('Calendar unavailable')
    } catch {
      setError(true)
      setView(v => v && { ...v, calendars: v.calendars.map(c => c.id === id ? { ...c, enabled: previous ?? !enabled } : c) })
    } finally { pending.current.delete(id); setSaving(new Set(pending.current)) }
  }
  const hideWithoutLink = async () => {
    if (!view) return
    const hide = !view.hideEventsWithoutCallLink
    setError(false)
    setView(v => v && { ...v, hideEventsWithoutCallLink: hide })
    try {
      if (!await window.notetaker.calendar.setHideWithoutLink(hide)) throw new Error('Calendar unavailable')
    } catch {
      setError(true)
      setView(v => v && { ...v, hideEventsWithoutCallLink: !hide })
    }
  }
  const selected = view?.calendars.filter(c => c.enabled) ?? []
  // the Mac's own calendars, apart from calendar links next to them
  const sys = view?.systemStatus ?? view?.status
  const removeLink = async (id: string) => {
    setBusy(true); setError(false)
    try { if (!await window.notetaker.calendar.removeLink(id)) throw new Error('Calendar unavailable') } catch { setError(true) } finally { setBusy(false); reload() }
  }
  const removeAccount = async (id: string) => {
    setBusy(true); setError(false)
    try { if (!await window.notetaker.calendar.removeAccount(id)) throw new Error('Calendar unavailable') } catch { setError(true) } finally { setBusy(false); reload() }
  }
  const summary = !view ? t('Loading calendars…')
    : view.status === 'error' ? t("Euraika-Notetaker couldn't read your calendars.")
    : view.status !== 'granted' ? (link ? t('Connect a calendar to see your meetings.') : t('Allow calendar access to choose your calendars.'))
    : !view.calendars.length ? (link ? t('Connect a calendar to see your meetings.') : t('No calendars found on this Mac.'))
    : !selected.length ? t('No calendars selected.')
    : selected.length === 1 ? [selected[0].name, selected[0].source].filter(Boolean).join(' · ')
    : `${selected[0].name} ${moreItems(selected.length - 1)}`
  const readFailed = view?.status === 'error' || sys === 'error'
  return <section data-testid="calendar-settings">
    <h2 className="settings-section-heading">{t('Calendars')}</h2>
    <div className="settings-group settings-calendars">
      {!link && <LoadingContent pending={!access}><ul><PermissionRow kind="calendar" status={access} onAsk={() => {
        void window.notetaker.permissions.request('calendar').then(() => { reload(); onAccessChanged?.() })
      }} /></ul></LoadingContent>}
      <button type="button" data-testid="calendar-settings-toggle" aria-expanded={open} aria-controls="settings-calendar-list" onClick={() => { expanded = !open; setOpen(expanded) }} className="settings-row settings-disclosure">
        <span className="settings-row-copy">
          <LoadingContent pending={!view} skeleton={<span className="settings-label settings-calendar-summary"><span className="loading-bar" style={{ width: 150 }} /></span>}><span data-testid="calendar-settings-summary" className="settings-label settings-calendar-summary" title={summary}>{summary}</span></LoadingContent>
          <span className="settings-description block">{t('Euraika-Notetaker reads these calendars and never changes them.')}</span>
        </span>
        <span className="settings-row-arrow"><ChevronDown size={16} aria-hidden="true" /></span>
      </button>
      <CalendarDisclosure id="settings-calendar-list" open={open}><div className="settings-calendar-list">
        <LoadingContent pending={!view} skeleton={<Loading layout="calendars" />}>{view && <>{readFailed && <div className="settings-row">
            <p className="settings-description settings-row-copy">{t("Euraika-Notetaker couldn't read your calendars.")}</p>
            <button className="workspace-button" onClick={reload}>{t('Try again')}</button>
          </div>}
          {!link && sys === 'granted' && !view.calendars.some((c) => !c.link && !c.account) && <p className="settings-row settings-description">{t('No calendars found on this Mac.')}</p>}
          {view.calendars.map((c) => <label key={c.id} data-testid="calendar-choice" className="settings-row settings-calendar-choice">
            <span className="settings-calendar-dot" style={{ backgroundColor: c.color }} aria-hidden="true" />
            <span className="settings-row-copy"><span className="settings-label">{c.name}</span><span className="settings-description block">{c.source}</span></span>
            <Checkbox checked={c.enabled} disabled={busy || saving.has(c.id)} onChange={(e) => void choose(c.id, e.target.checked)} />
            {c.link && <button type="button" data-testid="calendar-link-remove" className="workspace-button shrink-0" disabled={busy || saving.has(c.id)} onClick={(e) => { e.preventDefault(); void removeLink(c.id) }}>{t('Remove')}</button>}
          </label>)}</>}</LoadingContent>
        {view && view.status !== 'error' && <>
          <button ref={addButton} type="button" data-testid="calendar-link-add" className="settings-row settings-disclosure"
            aria-expanded={adding} aria-controls="settings-calendar-add" disabled={busy}
            onClick={() => { if (adding) closeForm(); else { setAccountForm(false); setForm('requested') } }}>
            <span className="settings-row-copy"><span className="settings-label">{t('Add a calendar by link')}</span>
              {!link && <span className="settings-description block">{t("Calendars from the Mac's Calendar app appear above automatically.")}</span>}
            </span><span className="settings-row-arrow"><ChevronDown size={16} aria-hidden="true" /></span>
          </button>
          <CalendarDisclosure id="settings-calendar-add" open={adding}>
            <div className="settings-calendar-link">
              <CalendarLinkForm only={link ? undefined : 'other'} autoFocus={form === 'requested'} onCancel={closeForm} onBusyChange={setBusy}
                onConnected={() => { closeForm(); reload() }} />
            </div>
          </CalendarDisclosure>
        </>}
        {view?.status === 'granted' && view.calendars.length > 0 && <div data-testid="calendar-options" className="settings-row">
          <div className="settings-row-copy">
            <p className="settings-label">{t('Hide events without a call link')}</p>
            <p id="calendar-call-link-description" className="settings-description">{t('Keep your agenda and reminders focused on calls.')}</p>
          </div>
          <SettingsToggle type="button" data-testid="calendar-call-link-toggle" role="switch" aria-checked={view.hideEventsWithoutCallLink}
            aria-label={t('Hide events without a call link')} aria-describedby="calendar-call-link-description" disabled={busy}
            onClick={hideWithoutLink} className="settings-toggle"><span className="settings-toggle-knob" /></SettingsToggle>
        </div>}
        {error && <p role="alert" className="settings-row text-danger">{t("Couldn't update your calendars. Try again.")}</p>}
      </div></CalendarDisclosure>
      {/* accounts stay in sight with the list folded: on a Mac it holds every calendar of the Calendar app */}
      {view && view.status !== 'error' && <>
        {accounts.map((a) => <div key={a.id} data-testid="calendar-account" className="settings-row">
          <span className="settings-row-copy"><span className="settings-label">{a.name}</span><span className="settings-description block">{a.user === a.name ? a.host : `${a.user} · ${a.host}`}</span></span>
          <button type="button" data-testid="calendar-account-remove" className="workspace-button shrink-0" disabled={busy} onClick={() => void removeAccount(a.id)}>{t('Remove')}</button>
        </div>)}
        {microsoft && <div className="settings-row">
          <span className="settings-row-copy"><span className="settings-label">{t('Microsoft 365 or Outlook.com')}</span>
            <span className="settings-description block">{msWaiting ? t('Finish signing in in your browser.') : t('Sign in with Microsoft in your browser to add your Outlook calendars.')}</span>
            {msError && <span role="alert" data-testid="calendar-microsoft-error" className="settings-description block text-danger">{accountErrorText(msError)}</span>}
          </span>
          {msWaiting
            ? <button type="button" data-testid="calendar-microsoft-cancel" className="workspace-button shrink-0" onClick={() => void window.notetaker.calendar.cancelMicrosoft()}>
              <LoaderCircle size={14} className="animate-spin" aria-hidden="true" />{t('Cancel')}</button>
            : <button type="button" data-testid="calendar-microsoft-connect" className="workspace-button shrink-0" disabled={busy} onClick={() => void signInMicrosoft()}>{t('Sign in')}</button>}
        </div>}
        <button type="button" data-testid="calendar-account-add" className="settings-row settings-disclosure"
          aria-expanded={accountForm} aria-controls="settings-calendar-account" disabled={busy} onClick={() => { if (!accountForm) setForm('closed'); setAccountForm(!accountForm) }}>
          <span className="settings-row-copy"><span className="settings-label">{t('Add a calendar account')}</span>
            <span className="settings-description block">{t('Sign in to a CalDAV calendar, such as Infomaniak, iCloud, Nextcloud or Fastmail.')}</span>
          </span><span className="settings-row-arrow"><ChevronDown size={16} aria-hidden="true" /></span>
        </button>
        <CalendarDisclosure id="settings-calendar-account" open={accountForm}>
          <div className="settings-calendar-link">
            <CalendarAccountForm autoFocus={accountForm} onCancel={() => setAccountForm(false)} onBusyChange={setBusy}
              onConnected={() => { setAccountForm(false); reload() }} />
          </div>
        </CalendarDisclosure>
      </>}
    </div>
  </section>
}
