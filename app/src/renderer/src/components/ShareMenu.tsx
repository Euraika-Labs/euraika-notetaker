import { usePopoverPresence } from '../motion'
import { retryToast, toasts } from './TrashToast'
import { Copy, Check, CircleAlert, FileDown, ShareTray } from './Icons'
import { useCallback, useEffect, useRef, useState, type KeyboardEvent } from 'react'
import { t } from '../../../shared/i18n'
import { command, onMac } from '../keys'
import { flushOpenNotes } from '../noteAutosave'
import { ChatiooShare } from './ChatiooShare'
import { shareTarget } from '../../../shared/exportNotes'
import type { NoteStatus } from '../../../shared/types'

type Feedback = { text: string; kind: 'copied' | 'saved' | 'notice' | 'error' }

/** Copy choices stay beside the meeting controls. Saving before use protects the latest edits. */
export function ShareMenu({ id, shown, status, hasEnhanced, beforeUse }: { id: string; shown: 'mine' | 'enhanced'; status: NoteStatus; hasEnhanced: boolean; beforeUse: () => Promise<boolean> }) {
  const [open, setOpen] = useState<false | 'pointer' | 'keyboard'>(false)
  const presence = usePopoverPresence(open)
  const [said, setSaid] = useState<Feedback>()
  const [chatioo, setChatioo] = useState(false)
  const root = useRef<HTMLDivElement>(null)
  const button = useRef<HTMLButtonElement>(null)
  const items = useRef<Array<HTMLButtonElement | null>>([])
  const timer = useRef<ReturnType<typeof setTimeout> | undefined>(undefined)
  const target = shareTarget(shown, status, hasEnhanced)

  const say = useCallback((text: string, kind: Feedback['kind'] = 'notice') => {
    setSaid({ text, kind })
    clearTimeout(timer.current)
    timer.current = setTimeout(() => setSaid(undefined), 2000)
  }, [])
  // a message belongs to the note it was said in
  useEffect(() => { setSaid(undefined); setOpen(false); setChatioo(false); return () => clearTimeout(timer.current) }, [id])

  const { side, writing, fellBack } = target
  const copy = useCallback(async (what: 'notes' | 'transcript', selected = shown) => {
    const { side, writing, fellBack } = shareTarget(selected, status, hasEnhanced)
    // the notes are still coming in: what is on screen is not whole, so nothing is copied
    if (what === 'notes' && writing) { say(t('Still generating your summary')); return }
    if (what === 'notes' && !await beforeUse()) { say(t("Couldn't save your latest changes. Try again before copying."), 'error'); return }
    const r = await window.notetaker.share.copy(id, what, side)
    say(r === 'failed' ? t("Couldn't copy. Try again.") : r === 'nothing' ? t('Nothing to copy yet') : what === 'notes' && fellBack ? t('Copied your notes') : t('Copied'),
      r === 'failed' ? 'error' : r === 'nothing' ? 'notice' : 'copied')
  }, [id, shown, status, hasEnhanced, beforeUse, say])
  const exporting = useRef(false)
  const save = async (retry = false) => {
    if (exporting.current) return
    const toastId = 'share-export-error-' + id
    toasts.close(toastId)
    const failed = (message: string) => retryToast(toastId, message, 'share-export-retry', () => save(true), 'share-export-error')
    setSaid(undefined)
    if (writing) { say(t('Still generating your summary')); return }
    exporting.current = true
    try {
      if (!await beforeUse() || (retry && !await flushOpenNotes())) { failed(t("Couldn't save your latest changes. Try again before exporting.")); return }
      if (retry && side === 'enhanced') {
        const current = await window.notetaker.notes.get(id)
        if (shareTarget(side, current.status, current.enhanced != null).writing) {
          failed(t('Still generating your summary'))
          return
        }
      }
      const r = await window.notetaker.share.save(id, side)
      if (r === 'saved') say(fellBack ? t('Saved your notes') : t('Saved'), 'saved')
      else if (r === 'failed') failed(t("Couldn't save the file"))
    } catch { failed(t("Couldn't save the file")) }
    finally { exporting.current = false }
  }
  /** the other exports: the notes are saved first, and only a failure or a missing recording is said */
  const exportAs = async (what: 'pdf' | 'srt' | 'vtt' | 'txt' | 'audio' | 'email') => {
    if (exporting.current) return
    setSaid(undefined)
    if ((what === 'pdf' || what === 'email') && writing) { say(t('Still generating your summary')); return }
    exporting.current = true
    try {
      if ((what === 'pdf' || what === 'email') && !await beforeUse()) { say(t("Couldn't save your latest changes. Try again before exporting."), 'error'); return }
      const n = window.notetaker.share
      const r = what === 'pdf' ? await n.exportPdf(id, side) : what === 'audio' ? await n.exportAudio(id) : what === 'email' ? await n.emailDraft(id, side) : await n.exportTranscript(id, what)
      if (r === 'saved') say(t('Saved'), 'saved')
      else if (r === 'missing') say(t('No recording to export'))
      else if (r === 'nothing') say(t('Nothing to share yet'))
      else if (r === 'failed') say(t("Couldn't save the file"), 'error')
    } catch { say(t("Couldn't save the file"), 'error') }
    finally { exporting.current = false }
  }
  /** the file is built from the saved summary, so the latest edits go first and a summary still being written waits */
  const openChatioo = async () => {
    if (writing) { say(t('Still generating your summary')); return }
    if (!await beforeUse()) { say(t("Couldn't save your latest changes. Try again before exporting."), 'error'); return }
    setChatioo(true)
  }
  const chatiooDone = (r: 'saved' | 'cancelled' | 'nothing' | 'toolarge' | 'badname' | 'failed') => {
    if (r === 'saved') say(t('Saved'), 'saved')
    else if (r === 'nothing') say(t('Nothing to share yet'))
    else if (r === 'toolarge') say(t('The file would be over 5 MB. Leave out the transcript or another part.'), 'error')
    else if (r === 'badname') say(t('The file name has to end in .chatioo.json.'), 'error')
    else if (r === 'failed') say(t("Couldn't save the file"), 'error')
  }
  const run = (fn: () => void) => { setOpen(false); button.current?.focus(); fn() }

  useEffect(() => {
    const key = (e: globalThis.KeyboardEvent) => {
      if (!e.repeat && command(e) && e.shiftKey && !e.altKey && !(onMac() && e.ctrlKey) && e.key.toLowerCase() === 'c') { e.preventDefault(); void copy('notes') }
    }
    window.addEventListener('keydown', key)
    return () => window.removeEventListener('keydown', key)
  }, [copy])

  useEffect(() => {
    if (!open) return
    items.current.find(item => item && !item.disabled)?.focus()
    const away = (e: MouseEvent) => { if (!root.current?.contains(e.target as Node)) setOpen(false) }
    document.addEventListener('mousedown', away)
    return () => document.removeEventListener('mousedown', away)
  }, [open])

  const onMenuKey = (e: KeyboardEvent) => {
    const list = items.current.filter((item) => item && !item.disabled) as HTMLButtonElement[]
    const at = list.indexOf(document.activeElement as HTMLButtonElement)
    if (e.key === 'Escape') { e.preventDefault(); e.stopPropagation(); setOpen(false); button.current?.focus() }
    else if (e.key === 'ArrowDown') { e.preventDefault(); list[(at + 1) % list.length]?.focus() }
    else if (e.key === 'ArrowUp') { e.preventDefault(); list[(at - 1 + list.length) % list.length]?.focus() }
    else if (e.key === 'Home') { e.preventDefault(); list[0]?.focus() }
    else if (e.key === 'End') { e.preventDefault(); list.at(-1)?.focus() }
    // Tab leaves from the button, so focus goes on to what follows it
    else if (e.key === 'Tab') { setOpen(false); button.current?.focus() }
  }

  const row = 'flex w-full items-center gap-2.5 rounded-xl px-3 py-2 text-start text-sm hover:bg-[var(--line)] focus-visible:bg-[var(--line)] focus-visible:outline-none'
  const copied = said?.kind === 'copied'
  const exportItem = (n: number, testid: string, what: Parameters<typeof exportAs>[0], label: string) => (
    <button ref={(el) => { items.current[n] = el }} role="menuitem" data-testid={testid} onClick={() => run(() => void exportAs(what))} className={row}>
      <FileDown size={15} aria-hidden="true" className="text-muted" />{label}
    </button>
  )
  return (
    <div ref={root} className="relative flex items-center gap-1.5">
      {/* Feedback does not resize the titlebar controls or compete with the centered wordmark. */}
      <span data-testid="share-said" data-tone={said?.kind} role="status" aria-live="polite" aria-atomic="true"
        className={`pointer-events-none absolute end-0 top-full z-20 mt-2 flex w-max max-w-[min(280px,calc(100vw-48px))] items-start gap-1.5 rounded-md text-xs text-muted ${said ? 'border border-line bg-float px-2.5 py-1.5 shadow-[var(--shadow-soft)]' : ''}`}>
        {said && <>
          {(said.kind === 'copied' || said.kind === 'saved') && <Check data-testid="share-success" size={12} aria-hidden="true" className="mt-px shrink-0" />}
          {said.kind === 'error' && <CircleAlert size={12} aria-hidden="true" className="mt-px shrink-0 text-danger" />}
          {said.text}
        </>}
      </span>
      <button ref={button} data-testid="share-button" data-state={copied ? 'copied' : 'idle'} aria-haspopup="menu" aria-expanded={!!open} title={t('Share')}
        onKeyDown={(e) => { if (e.key === 'ArrowDown') { e.preventDefault(); setOpen('keyboard') } }}
        onClick={(e) => setOpen((o) => o ? false : e.detail > 0 ? 'pointer' : 'keyboard')} className="ghost-btn">
        {/* the status under the button confirms a copy; the button itself stays put */}
        <ShareTray size={14} aria-hidden="true" />{t('Share')}
      </button>
      {presence.value && (
        <div data-testid="share-menu" {...presence.props} role="menu" aria-label={t('Share')} onKeyDown={onMenuKey}
          className="menu-entry absolute end-0 top-full z-[80] mt-2 w-60 rounded-xl border border-line bg-float p-1.5 text-ink shadow-[var(--shadow)]">
          <button ref={(el) => { items.current[0] = el }} role="menuitem" data-testid="share-copy-summary" disabled={!hasEnhanced && !writing}
            onClick={() => run(() => void copy('notes', 'enhanced'))} className={`${row} disabled:opacity-40`}>
            <Copy size={15} aria-hidden="true" className="flex-none text-muted" />{t('Copy summary')}
          </button>
          <button ref={(el) => { items.current[1] = el }} role="menuitem" data-testid="share-copy-notes" onClick={() => run(() => void copy('notes', 'mine'))} className={row}>
            <Copy size={15} aria-hidden="true" className="flex-none text-muted" /><span className="flex-1">{t('Copy my notes')}</span>
          </button>
          <button ref={(el) => { items.current[2] = el }} role="menuitem" data-testid="share-copy-transcript" onClick={() => run(() => void copy('transcript'))} className={row}>
            <Copy size={15} aria-hidden="true" className="flex-none text-muted" />{t('Copy transcript')}
          </button>
          <div role="separator" className="meeting-menu-divider" />
          <button ref={(el) => { items.current[3] = el }} role="menuitem" data-testid="share-export" onClick={() => run(() => void save())} className={row}>
            <FileDown size={15} aria-hidden="true" className="text-muted" />{t('Save Markdown…')}
          </button>
          {exportItem(4, 'share-export-pdf', 'pdf', t('Save PDF…'))}
          {exportItem(5, 'share-export-srt', 'srt', t('Save transcript as SRT…'))}
          {exportItem(6, 'share-export-vtt', 'vtt', t('Save transcript as VTT…'))}
          {exportItem(7, 'share-export-audio', 'audio', t('Save recording…'))}
          {exportItem(8, 'share-email-draft', 'email', t('Email notes…'))}
          <button ref={(el) => { items.current[9] = el }} role="menuitem" data-testid="share-chatioo" onClick={() => run(() => void openChatioo())} className={row}>
            <FileDown size={15} aria-hidden="true" className="text-muted" />{t('Share with Chatioo…')}
          </button>
        </div>
      )}
      {chatioo && <ChatiooShare id={id} onClose={() => setChatioo(false)} onDone={chatiooDone} />}
    </div>
  )
}
