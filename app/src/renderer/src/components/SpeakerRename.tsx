import { useId, useState } from 'react'
import { t } from '../../../shared/i18n'

/**
 * A speaker's label that opens a small inline form to rename them: every line they said, or just this one.
 * `from` is the speaker as stored (null for the unnamed other side), `segmentId` the turn's first line.
 */
export function SpeakerRename({ meetingId, label, from, segmentId, attendees = [] }: {
  meetingId: string; label: string; from: string | null; segmentId?: number; attendees?: string[]
}) {
  const [open, setOpen] = useState(false)
  const [name, setName] = useState('')
  const [all, setAll] = useState(true)
  const list = useId()
  if (!open) return <button type="button" data-testid="speaker-rename-trigger" className="ghost-btn" title={t('Rename')} onClick={(e) => { e.stopPropagation(); setName(from ?? ''); setOpen(true) }}>{label}</button>
  const save = async () => {
    const to = name.trim()
    if (!to) return
    await window.notetaker.transcript.renameSpeaker(meetingId, from, to, all || segmentId === undefined ? undefined : segmentId).catch(console.error)
    setOpen(false)
  }
  return (
    <form className="inline-flex items-center gap-2" onSubmit={(e) => { e.preventDefault(); void save() }} onKeyDown={(e) => { if (e.key === 'Escape') { e.stopPropagation(); setOpen(false) } }}>
      <input autoFocus data-testid="speaker-rename-input" list={list} aria-label={t('Rename')} maxLength={80} value={name} onChange={(e) => setName(e.target.value)} className="summary-regenerate-input" />
      <datalist id={list}>{attendees.map((a) => <option key={a} value={a} />)}</datalist>
      <label className="flex items-center gap-1"><input type="checkbox" data-testid="speaker-rename-all" checked={all || segmentId === undefined} disabled={segmentId === undefined} onChange={(e) => setAll(e.target.checked)} />{t('Rename all occurrences')}</label>
      <button type="submit" data-testid="speaker-rename-save" disabled={!name.trim()} className="workspace-button primary">{t('Save')}</button>
    </form>
  )
}
