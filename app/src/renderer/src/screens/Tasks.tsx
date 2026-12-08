import { useCallback, useEffect, useRef, useState } from 'react'
import type { ActionItem } from '../../../shared/tasks'
import { t } from '../../../shared/i18n'
import { Checkbox } from '../components/Checkbox'
import { InlineError } from '../components/InlineError'
import { dayLabel } from '../dates'

type Tab = 'open' | 'done' | 'all'
const TABS: { id: Tab; label: () => string }[] = [
  { id: 'open', label: () => t('Open') },
  { id: 'done', label: () => t('Completed') },
  { id: 'all', label: () => t('All') },
]

/** Every action item found in the notes of all meetings; `open` navigates to a meeting by id. */
export function Tasks({ open }: { open: (id: string) => void }) {
  const [tab, setTab] = useState<Tab>('open')
  const [query, setQuery] = useState('')
  const [items, setItems] = useState<ActionItem[]>()
  const [failed, setFailed] = useState(false)
  const sequence = useRef(0)
  const reload = useCallback(() => {
    const mine = ++sequence.current
    window.notetaker.tasks.list({ status: tab, query: query.trim() || undefined })
      .then((r) => { if (mine === sequence.current) { setFailed(false); setItems(r) } })
      .catch(() => { if (mine === sequence.current) setFailed(true) })
  }, [tab, query])
  useEffect(() => {
    reload()
    return window.notetaker.tasks.onChange(reload)
  }, [reload])
  // notes may have changed since the last visit: read them once on entering
  useEffect(() => { void window.notetaker.tasks.syncAll().catch(() => undefined) }, [])

  return <div data-testid="tasks-screen" className="native-folder">
    <div className="native-library">
      <h1>{t('Tasks')}</h1>
      <div role="tablist" className="tasks-filters">
        {TABS.map((x) => <button key={x.id} role="tab" aria-selected={tab === x.id} data-testid={`tasks-filter-${x.id}`} className={`workspace-button no-drag${tab === x.id ? ' active' : ''}`} onClick={() => setTab(x.id)}>{x.label()}</button>)}
        <input data-testid="tasks-search" type="search" value={query} placeholder={t('Search tasks or owners')} aria-label={t('Search tasks or owners')} onChange={(e) => setQuery(e.target.value)} />
      </div>
      {failed && <InlineError testId="tasks-read-error" retry={reload} />}
      {items && !items.length && !failed && <p data-testid="tasks-none" className="trash-note">{tab === 'done' ? t('No completed tasks yet.') : t('No tasks. Action items from your meeting notes show up here.')}</p>}
      <ul aria-label={t('Tasks')}>
        {items?.map((i) => <li key={i.id} data-testid="task-row" className="native-meeting-row">
          <Checkbox data-testid="task-checkbox" checked={i.done} aria-label={i.text} onChange={(e) => { const done = e.target.checked; setItems((cur) => cur?.map((x) => x.id === i.id ? { ...x, done } : x)); void window.notetaker.tasks.toggle(i.id, done) }} />
          <span className="task-text" style={i.done ? { textDecoration: 'line-through', opacity: 0.6 } : undefined}>{i.text}</span>
          {i.owner && <span data-testid="task-owner" className="task-badge">{i.owner}</span>}
          {i.due && <span data-testid="task-due" className="task-badge">{t('Due {date}', { date: i.due })}</span>}
          <button data-testid="task-meeting" className="ghost-btn" title={dayLabel(i.startedAt)} onClick={() => open(i.meetingId)}>{i.meetingTitle}</button>
        </li>)}
      </ul>
    </div>
  </div>
}
