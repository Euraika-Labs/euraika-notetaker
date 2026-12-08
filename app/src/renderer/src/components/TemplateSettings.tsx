import { useCallback, useEffect, useState } from 'react'
import { t } from '../../../shared/i18n'
import type { SummaryTemplate } from '../../../shared/templates'

/** Settings, Recording & notes: the built-in summary templates, and the person's own to add, edit and delete */
export function TemplateSettings() {
  const [templates, setTemplates] = useState<SummaryTemplate[]>([])
  /** the template being edited; '' is a new one */
  const [editing, setEditing] = useState<string | null>(null)
  const [name, setName] = useState('')
  const [prompt, setPrompt] = useState('')
  const load = useCallback(() => { void window.notetaker.templates.list().then(setTemplates).catch(console.error) }, [])
  useEffect(load, [load])
  const edit = (x?: SummaryTemplate) => { setEditing(x?.id ?? ''); setName(x?.name ?? ''); setPrompt(x?.prompt ?? '') }
  const save = async () => {
    if (!name.trim() || !prompt.trim()) return
    if (editing) await window.notetaker.templates.update(editing, { name, prompt })
    else await window.notetaker.templates.create({ name, prompt })
    setEditing(null); load()
  }
  const remove = async (id: string) => { await window.notetaker.templates.delete(id); if (editing === id) setEditing(null); load() }
  return (
    <section data-testid="template-settings" aria-label={t('Summary templates')} className="flex flex-col gap-2">
      <h3 className="font-medium">{t('Summary templates')}</h3>
      <ul className="flex flex-col gap-1">
        {templates.map((x) => (
          <li key={x.id} data-testid="template-row" className="flex items-center justify-between gap-2">
            <span title={x.prompt}>{x.name}</span>
            {!x.builtIn && <span className="flex gap-1">
              <button type="button" data-testid="template-edit" className="workspace-button" onClick={() => edit(x)}>{t('Edit')}</button>
              <button type="button" data-testid="template-delete" className="workspace-button" onClick={() => void remove(x.id)}>{t('Delete')}</button>
            </span>}
          </li>
        ))}
      </ul>
      {editing === null
        ? <button type="button" data-testid="template-add" className="workspace-button self-start" onClick={() => edit()}>{t('Add template')}</button>
        : <form className="flex flex-col gap-2" onSubmit={(e) => { e.preventDefault(); void save() }}>
          <input data-testid="template-name-input" aria-label={t('Name')} maxLength={80} value={name} onChange={(e) => setName(e.target.value)} />
          <textarea data-testid="template-prompt-input" aria-label={t('Template')} rows={4} maxLength={2000} value={prompt} onChange={(e) => setPrompt(e.target.value)} />
          <span className="flex gap-2">
            <button type="submit" data-testid="template-save" disabled={!name.trim() || !prompt.trim()} className="workspace-button primary">{t('Save')}</button>
            <button type="button" className="workspace-button" onClick={() => setEditing(null)}>{t('Cancel')}</button>
          </span>
        </form>}
    </section>
  )
}
