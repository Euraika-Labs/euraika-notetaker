import { randomUUID } from 'node:crypto'
import { ipcMain } from 'electron'
import { BUILT_IN_TEMPLATES, builtInTemplate, isBuiltInTemplateId, type SummaryTemplate } from '../../shared/templates'
import { isId, text } from '../ipcArgs'
import type { Store } from '../store'

export const TEMPLATE_NAME_MAX = 80
export const TEMPLATE_PROMPT_MAX = 2000

type Row = Record<string, unknown>
const fromRow = (r: Row): SummaryTemplate => ({ id: String(r.id), name: String(r.name), prompt: String(r.prompt), createdAt: Number(r.created_at) })

/** built-in templates first, then the person's own, oldest first */
export function listTemplates(store: Store): SummaryTemplate[] {
  const custom = (store.db.prepare('SELECT id, name, prompt, created_at FROM summary_templates ORDER BY created_at, id').all() as Row[]).map(fromRow)
  return [...BUILT_IN_TEMPLATES, ...custom]
}

export function getTemplate(store: Store, id: string): SummaryTemplate | undefined {
  const b = builtInTemplate(id)
  if (b) return b
  const r = store.db.prepare('SELECT id, name, prompt, created_at FROM summary_templates WHERE id = ?').get(id) as Row | undefined
  return r && fromRow(r)
}

const clean = (name: string, prompt: string) => ({ name: name.trim().slice(0, TEMPLATE_NAME_MAX), prompt: prompt.trim().slice(0, TEMPLATE_PROMPT_MAX) })

export function createTemplate(store: Store, input: { name: string; prompt: string }): SummaryTemplate | null {
  const { name, prompt } = clean(input.name, input.prompt)
  if (!name || !prompt) return null
  const t: SummaryTemplate = { id: randomUUID(), name, prompt, createdAt: Date.now() }
  store.db.prepare('INSERT INTO summary_templates (id, name, prompt, created_at) VALUES (?, ?, ?, ?)').run(t.id, t.name, t.prompt, t.createdAt)
  return t
}

/** built-in templates are fixed: null for those and for an unknown id */
export function updateTemplate(store: Store, id: string, patch: { name?: string; prompt?: string }): SummaryTemplate | null {
  const cur = isBuiltInTemplateId(id) ? undefined : getTemplate(store, id)
  if (!cur) return null
  const { name, prompt } = clean(patch.name ?? cur.name, patch.prompt ?? cur.prompt)
  if (!name || !prompt) return null
  store.db.prepare('UPDATE summary_templates SET name = ?, prompt = ? WHERE id = ?').run(name, prompt, id)
  return { ...cur, name, prompt }
}

/** a deleted template stops being any folder's default, so those folders fall back to the built-in one */
export function deleteTemplate(store: Store, id: string): boolean {
  if (isBuiltInTemplateId(id)) return false
  store.db.exec('BEGIN')
  try {
    const r = store.db.prepare('DELETE FROM summary_templates WHERE id = ?').run(id)
    if (!Number(r.changes)) { store.db.exec('ROLLBACK'); return false }
    store.db.prepare('UPDATE folders SET default_template_id = NULL WHERE default_template_id = ?').run(id)
    store.db.exec('COMMIT')
    return true
  } catch (e) { store.db.exec('ROLLBACK'); throw e }
}

export function getFolderDefaultTemplate(store: Store, folderId: string): string | null {
  const r = store.db.prepare('SELECT default_template_id AS t FROM folders WHERE id = ?').get(folderId) as Row | undefined
  return r?.t == null ? null : String(r.t)
}

export function setFolderDefaultTemplate(store: Store, folderId: string, templateId: string | null): boolean {
  if (!store.folder(folderId) || (templateId !== null && !getTemplate(store, templateId))) return false
  store.db.prepare('UPDATE folders SET default_template_id = ? WHERE id = ?').run(templateId, folderId)
  return true
}

/** the explicit choice, else the default of the first of the meeting's folders that has one, else the built-in default */
export function resolveTemplateForMeeting(store: Store, meetingId: string, explicitTemplateId?: string): SummaryTemplate {
  const explicit = explicitTemplateId ? getTemplate(store, explicitTemplateId) : undefined
  if (explicit) return explicit
  for (const f of store.foldersOf(meetingId)) {
    const id = getFolderDefaultTemplate(store, f.id)
    const t = id ? getTemplate(store, id) : undefined
    if (t) return t
  }
  return BUILT_IN_TEMPLATES[0]
}

/** what the notes prompt gets: nothing for the built-in default, so notes without a template read as they always did */
export function templatePromptFor(store: Store, meetingId: string, templateId?: string): string | undefined {
  const t = resolveTemplateForMeeting(store, meetingId, templateId)
  return t.id === BUILT_IN_TEMPLATES[0].id ? undefined : t.prompt
}

export function hookTemplates(d: { store: Store }) {
  const { store } = d
  ipcMain.handle('templates:list', () => listTemplates(store))
  ipcMain.handle('templates:create', (_e, input: unknown) => {
    const o = (input ?? {}) as Record<string, unknown>
    const name = text(o.name, TEMPLATE_NAME_MAX * 2), prompt = text(o.prompt, TEMPLATE_PROMPT_MAX * 2)
    return name !== undefined && prompt !== undefined ? createTemplate(store, { name, prompt }) : null
  })
  ipcMain.handle('templates:update', (_e, id: unknown, patch: unknown) => {
    const o = (patch ?? {}) as Record<string, unknown>
    return isId(id) ? updateTemplate(store, id, { name: text(o.name, TEMPLATE_NAME_MAX * 2), prompt: text(o.prompt, TEMPLATE_PROMPT_MAX * 2) }) : null
  })
  ipcMain.handle('templates:delete', (_e, id: unknown) => isId(id) && deleteTemplate(store, id))
  ipcMain.handle('templates:set-folder-default', (_e, folderId: unknown, templateId: unknown) =>
    isId(folderId) && (templateId === null || isId(templateId)) && setFolderDefaultTemplate(store, folderId, templateId))
  ipcMain.handle('templates:get-folder-default', (_e, folderId: unknown) => (isId(folderId) ? getFolderDefaultTemplate(store, folderId) : null))
}
