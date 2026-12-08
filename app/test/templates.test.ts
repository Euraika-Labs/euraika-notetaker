import { afterEach, describe, expect, it, vi } from 'vitest'
import { mkdtempSync, rmSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { openStore, type Store } from '../src/main/store'
import { createTemplate, deleteTemplate, listTemplates, resolveTemplateForMeeting, setFolderDefaultTemplate, getFolderDefaultTemplate, templatePromptFor, updateTemplate } from '../src/main/notes/templates'
import { enhancePrompt } from '../src/main/notes/enhance'

vi.mock('electron', () => ({ ipcMain: { handle: vi.fn() } }))

const dirs: string[] = []
const stores: Store[] = []
function fresh(): Store {
  const d = mkdtempSync(join(tmpdir(), 'euraika-notetaker-templates-'))
  dirs.push(d)
  const s = openStore(join(d, 'euraika-notetaker.db'))
  stores.push(s)
  return s
}
afterEach(() => {
  stores.splice(0).forEach((s) => s.close())
  dirs.splice(0).forEach((d) => rmSync(d, { recursive: true, force: true }))
})
const meeting = (s: Store) => s.createMeeting({ title: 'M', startedAt: 1, endedAt: null, eventId: null, app: null, attendees: [], state: 'done' })

describe('summary templates', () => {
  it('lists built-ins first, then custom ones; built-ins are fixed', () => {
    const s = fresh()
    const t = createTemplate(s, { name: ' Mine ', prompt: 'Be brief' })!
    expect(t.name).toBe('Mine')
    const all = listTemplates(s)
    expect(all[0].id).toBe('default')
    expect(all.at(-1)!.id).toBe(t.id)
    expect(updateTemplate(s, 'sales', { name: 'x' })).toBeNull()
    expect(deleteTemplate(s, 'sales')).toBe(false)
    expect(updateTemplate(s, t.id, { prompt: 'Longer' })).toMatchObject({ name: 'Mine', prompt: 'Longer' })
    expect(createTemplate(s, { name: '', prompt: 'x' })).toBeNull()
  })

  it('resolves explicit, then folder default, then built-in; deleting clears the folder default', () => {
    const s = fresh()
    const m = meeting(s)
    expect(resolveTemplateForMeeting(s, m.id).id).toBe('default')
    expect(templatePromptFor(s, m.id)).toBeUndefined()
    const f = s.createFolder('Sales')
    s.addToFolder(f.id, m.id)
    const t = createTemplate(s, { name: 'Mine', prompt: 'Be brief' })!
    expect(setFolderDefaultTemplate(s, f.id, t.id)).toBe(true)
    expect(setFolderDefaultTemplate(s, f.id, 'nope')).toBe(false)
    expect(getFolderDefaultTemplate(s, f.id)).toBe(t.id)
    expect(resolveTemplateForMeeting(s, m.id).id).toBe(t.id)
    expect(resolveTemplateForMeeting(s, m.id, 'standup').id).toBe('standup')
    expect(templatePromptFor(s, m.id)).toBe('Be brief')
    expect(deleteTemplate(s, t.id)).toBe(true)
    expect(getFolderDefaultTemplate(s, f.id)).toBeNull()
    expect(resolveTemplateForMeeting(s, m.id).id).toBe('default')
  })

  it('adds the template to the notes prompt and keeps grounding', () => {
    const base = { title: 'T', attendees: [], mine: '', transcript: 'You: hi', language: 'English' }
    expect(enhancePrompt(base)).not.toContain('Use this template')
    const p = enhancePrompt({ ...base, templatePrompt: 'Sections: A, B' })
    expect(p).toContain('Use this template')
    expect(p).toContain('"Sections: A, B"')
    expect(p).toContain('Use only what was said or typed')
  })
})
