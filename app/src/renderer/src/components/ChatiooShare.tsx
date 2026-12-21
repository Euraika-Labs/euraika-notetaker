import { useEffect, useState } from 'react'
import { t } from '../../../shared/i18n'
import { Modal, ModalClose } from './Modal'
import { Checkbox } from './Checkbox'

type Part = Awaited<ReturnType<typeof window.notetaker.share.chatiooParts>>[number]

/** Nothing is ticked at first: the person picks what goes into the file, which stays on this Mac until they import it in Chatioo. */
export function ChatiooShare({ id, onClose, onDone }: { id: string; onClose: () => void; onDone: (r: Awaited<ReturnType<typeof window.notetaker.share.chatiooSave>>) => void }) {
  const [available, setAvailable] = useState<Part[]>()
  const [chosen, setChosen] = useState<Part[]>([])
  const [busy, setBusy] = useState(false)
  useEffect(() => { void window.notetaker.share.chatiooParts(id).then(setAvailable, () => setAvailable([])) }, [id])
  const labels: Record<Part, string> = { summary: t('Summary'), decisions: t('Decisions'), actions: t('Action items'), transcript: t('Transcript') }
  const save = async () => {
    setBusy(true)
    try { onDone(await window.notetaker.share.chatiooSave(id, chosen)) } catch { onDone('failed') }
    onClose()
  }
  return (
    <Modal testId="chatioo-share" title={t('Share with Chatioo')} busy={busy} onCancel={onClose}
      description={t('Choose what goes into the file. Nothing is sent. In Chatioo you pick the meeting, import the file and approve it again there. Audio, your private notes and meeting details are never included.')}>
      <div className="flex flex-col gap-2 px-5 pb-4 text-sm">
        {available && !available.length && <p data-testid="chatioo-none" className="text-muted">{t('Nothing to share yet')}</p>}
        {available?.map((p) => (
          <label key={p} className="flex items-center gap-2.5">
            <Checkbox data-testid={`chatioo-part-${p}`} checked={chosen.includes(p)} disabled={busy}
              onChange={(e) => setChosen((c) => e.target.checked ? [...c, p] : c.filter((x) => x !== p))} />
            {labels[p]}
          </label>
        ))}
      </div>
      <div className="modal-actions">
        <button data-testid="chatioo-save" disabled={!chosen.length || busy} onClick={() => void save()} className="modal-button primary">{t('Save file…')}</button>
        <ModalClose data-dialog-cancel data-testid="chatioo-cancel" disabled={busy} className="workspace-button">{t('Cancel')}</ModalClose>
      </div>
    </Modal>
  )
}
