import { app, BrowserWindow, clipboard, ClipboardItem, dialog, ipcMain, shell, ShareMenu } from 'electron'
import { constants } from 'node:fs'
import { copyFile, mkdtemp, rename, rm, writeFile } from 'node:fs/promises'
import { dirname, extname, join } from 'node:path'
import { CHATIOO_SUFFIX, chatiooFile, chatiooParts } from '../shared/chatiooDraft'
import { fileNameFor, mailtoUrl, toClipboard, toMarkdownFile, toPlainTranscript, toPrintableHtml, toSrt, toVtt, transcriptClipboard } from '../shared/exportNotes'
import type { Store } from './store'
import { isFake } from './paths'
import { t } from '../shared/i18n'
import { projectWebsite } from '../shared/project'

/** the notes on the side shown, falling back to the person's own when the enhanced ones are not there */
function notesOf(store: Pick<Store, 'notes'>, id: string, side: unknown) {
  const { mine, enhanced } = store.notes(id)
  return side === 'enhanced' && enhanced != null ? { md: enhanced, summary: true } : { md: mine, summary: false }
}

/**
 * Copy and export. The window only says which meeting and which side; the text is built here from what is saved,
 * and the file goes where the save dialog says, never to a path the window made up.
 */
export function hookShare(d: { store: Pick<Store, 'meeting' | 'notes' | 'segments'>; window: () => BrowserWindow | undefined; includeRecordingCredit: () => boolean
  /** the meeting's finished recordings, for Export audio */
  audio?: (id: string) => Promise<Array<{ track: 'me' | 'them'; path: string }>> }) {
  const stem = (title: string, startedAt: number) => fileNameFor(title, startedAt).replace(/\.md$/, '')
  /** where a file goes: tests name it themselves, people get the system's save panel */
  const savePath = async (title: string, defaultName: string, ext: string, name: string): Promise<string | undefined> => {
    if (isFake() && process.env.EURAIKA_NOTETAKER_EXPORT_PATH) return process.env.EURAIKA_NOTETAKER_EXPORT_PATH
    const opts = { title, defaultPath: join(app.getPath('documents'), defaultName), filters: [{ name, extensions: [ext] }] }
    const win = d.window()
    const r = win ? await dialog.showSaveDialog(win, opts) : await dialog.showSaveDialog(opts)
    return r.canceled || !r.filePath ? undefined : r.filePath
  }
  /** a whole file or none: a failed write never truncates an earlier export */
  const writeWhole = async (path: string, data: string | Buffer, privateFile = false) => {
    const staging = await mkdtemp(join(dirname(path), '.euraika-notetaker-export-'))
    try {
      // a private file is readable by this person only, and what is logged never names a path
      await writeFile(join(staging, 'file'), data, privateFile ? { mode: 0o600 } : undefined)
      await rename(join(staging, 'file'), path)
    } finally { await rm(staging, { recursive: true, force: true }).catch((err) => console.warn('export cleanup failed', privateFile ? (err as NodeJS.ErrnoException).code : err)) }
  }
  const printPdf = async (html: string): Promise<Buffer> => {
    if (isFake()) return Buffer.from('%PDF-1.4\n% fake export\n')
    // nothing in the page may load or run: it is only laid out and printed
    const win = new BrowserWindow({ show: false, webPreferences: { sandbox: true, javascript: false } })
    try {
      await win.loadURL(`data:text/html;charset=utf-8,${encodeURIComponent(html)}`)
      return await win.webContents.printToPDF({ printBackground: true, pageSize: 'A4' })
    } finally { win.destroy() }
  }
  const side = (v: unknown) => (v === 'enhanced' ? 'enhanced' : 'mine')

  ipcMain.handle('share:export-pdf', async (_e, id: unknown, which: unknown): Promise<'saved' | 'cancelled' | 'failed'> => {
    const m = typeof id === 'string' ? d.store.meeting(id) : undefined
    if (!m) return 'failed'
    try {
      const path = await savePath(t('Save PDF…'), `${stem(m.title, m.startedAt)}.pdf`, 'pdf', 'PDF')
      if (!path) return 'cancelled'
      const n = notesOf(d.store, m.id, side(which))
      await writeWhole(path, await printPdf(toPrintableHtml(m, n.md, d.store.segments(m.id), n.summary && d.includeRecordingCredit())))
      return 'saved'
    } catch (err) { console.error('pdf export failed', err); return 'failed' }
  })
  ipcMain.handle('share:export-transcript', async (_e, id: unknown, format: unknown): Promise<'saved' | 'cancelled' | 'failed'> => {
    const m = typeof id === 'string' ? d.store.meeting(id) : undefined
    if (!m || (format !== 'srt' && format !== 'vtt' && format !== 'txt')) return 'failed'
    try {
      const segments = d.store.segments(m.id)
      const text = format === 'srt' ? toSrt(segments) : format === 'vtt' ? toVtt(segments) : toPlainTranscript(segments)
      if (!segments.some((s) => s.text.trim())) return 'failed'
      const path = await savePath('', `${stem(m.title, m.startedAt)}.${format}`, format, format.toUpperCase())
      if (!path) return 'cancelled'
      await writeWhole(path, text)
      return 'saved'
    } catch (err) { console.error('transcript export failed', err); return 'failed' }
  })
  ipcMain.handle('share:export-audio', async (_e, id: unknown): Promise<'saved' | 'cancelled' | 'missing' | 'failed'> => {
    const m = typeof id === 'string' ? d.store.meeting(id) : undefined
    if (!m) return 'failed'
    try {
      const tracks = (await d.audio?.(m.id)) ?? []
      if (!tracks.length) return 'missing'
      let dir: string | undefined = isFake() ? process.env.EURAIKA_NOTETAKER_EXPORT_DIR : undefined
      if (!dir) {
        const opts = { title: t('Save recording…'), buttonLabel: t('Choose'), defaultPath: app.getPath('documents'), properties: ['openDirectory' as const, 'createDirectory' as const] }
        const win = d.window()
        const r = win ? await dialog.showOpenDialog(win, opts) : await dialog.showOpenDialog(opts)
        if (r.canceled || !r.filePaths[0]) return 'cancelled'
        dir = r.filePaths[0]
      }
      for (const { track, path } of tracks) {
        const base = `${stem(m.title, m.startedAt)} - ${track}`
        // never over a file that is already there
        for (let i = 1; ; i++) {
          const name = `${base}${i > 1 ? ` (${i})` : ''}${extname(path)}`
          if (name.includes('/') || name.includes('\\')) throw new Error('bad export name')
          try { await copyFile(path, join(dir, name), constants.COPYFILE_EXCL); break }
          catch (e) { if ((e as NodeJS.ErrnoException).code !== 'EEXIST' || i > 99) throw e }
        }
      }
      return 'saved'
    } catch (err) { console.error('audio export failed', err); return 'failed' }
  })
  const chatiooAvailable = (id: string) => chatiooParts(d.store.notes(id).enhanced, d.store.segments(id))
  ipcMain.handle('share:chatioo-parts', (_e, id: unknown) => (typeof id === 'string' && d.store.meeting(id) ? Object.keys(chatiooAvailable(id)) : []))
  ipcMain.handle('share:chatioo-save', async (_e, id: unknown, chosen: unknown): Promise<'saved' | 'cancelled' | 'nothing' | 'toolarge' | 'badname' | 'failed'> => {
    const m = typeof id === 'string' ? d.store.meeting(id) : undefined
    if (!m) return 'failed'
    try {
      const json = chatiooFile(chatiooAvailable(m.id), chosen)
      if (json === 'nothing' || json === 'toolarge') return json
      // a name that says nothing about the meeting, so the file name leaks nothing either
      const path = await savePath(t('Share with Chatioo'), `meeting${CHATIOO_SUFFIX}`, 'json', 'Chatioo')
      if (!path) return 'cancelled'
      // the name is never changed for the person: that could land on another file they did not agree to replace
      if (!path.toLowerCase().endsWith(CHATIOO_SUFFIX)) return 'badname'
      await writeWhole(path, json, true)
      return 'saved'
    } catch (err) { console.error('chatioo export failed', (err as NodeJS.ErrnoException).code ?? 'unknown'); return 'failed' }
  })
  ipcMain.handle('share:email-draft', async (_e, id: unknown, which: unknown): Promise<'opened' | 'nothing' | 'failed'> => {
    const m = typeof id === 'string' ? d.store.meeting(id) : undefined
    if (!m) return 'failed'
    const md = notesOf(d.store, m.id, side(which)).md
    if (!md.trim()) return 'nothing'
    try {
      if (!isFake()) await shell.openExternal(mailtoUrl(m, md))
      return 'opened'
    } catch (err) { console.error('email draft failed', err); return 'failed' }
  })

  ipcMain.handle('share:app-link', (event, x: unknown, y: unknown) => {
    const win = d.window()
    if (process.platform !== 'darwin' || !win || win.isDestroyed() || win.webContents !== event.sender || event.senderFrame !== event.sender.mainFrame) return false
    if (typeof x !== 'number' || typeof y !== 'number' || !Number.isFinite(x) || !Number.isFinite(y)) return false
    const zoom = event.sender.getZoomFactor()
    const [width, height] = win.getContentSize()
    new ShareMenu({ urls: [projectWebsite] }).popup({
      window: win,
      x: Math.max(0, Math.min(width - 1, Math.round(x * zoom))),
      y: Math.max(0, Math.min(height - 1, Math.round(y * zoom))),
    })
    return true
  })
  ipcMain.handle('share:copy', async (_e, id: unknown, what: unknown, side: unknown): Promise<'copied' | 'nothing' | 'failed'> => {
    if (typeof id !== 'string' || (what !== 'notes' && what !== 'transcript')) return 'nothing'
    const notes = what === 'notes' ? notesOf(d.store, id, side) : null
    const data = notes
      ? toClipboard(notes.md, notes.summary && d.includeRecordingCredit())
      : transcriptClipboard(d.store.segments(id))
    if (!data.text.trim()) return 'nothing'
    try {
      await clipboard.write([new ClipboardItem({ 'text/plain': data.text, 'text/html': data.html })])
      return 'copied'
    } catch (err) {
      console.error('copy failed', err)
      return 'failed'
    }
  })
  ipcMain.handle('share:save', async (_e, id: unknown, side: unknown): Promise<'saved' | 'cancelled' | 'failed'> => {
    const m = typeof id === 'string' ? d.store.meeting(id) : undefined
    if (!m) return 'failed'
    // tests name the file themselves; people get the Mac's save panel
    let path: string | undefined = isFake() ? process.env.EURAIKA_NOTETAKER_EXPORT_PATH : undefined
    if (!path) {
      const opts = { title: t('Export Markdown'), defaultPath: join(app.getPath('documents'), fileNameFor(m.title, m.startedAt)), filters: [{ name: 'Markdown', extensions: ['md'] }] }
      const win = d.window()
      const r = win ? await dialog.showSaveDialog(win, opts) : await dialog.showSaveDialog(opts)
      if (r.canceled || !r.filePath) return 'cancelled'
      path = r.filePath
    }
    let staging: string | undefined
    try {
      // Stage on the destination's filesystem: a failed write must not truncate an earlier export.
      staging = await mkdtemp(join(dirname(path), '.euraika-notetaker-export-'))
      const file = join(staging, 'notes.md')
      await writeFile(file, toMarkdownFile(m, notesOf(d.store, m.id, side).md, d.store.segments(m.id), d.includeRecordingCredit()), 'utf8')
      await rename(file, path)
      return 'saved'
    } catch (err) {
      console.error('export failed', err)
      return 'failed'
    } finally {
      if (staging) await rm(staging, { recursive: true, force: true }).catch((err) => console.warn('export cleanup failed', err))
    }
  })
}
