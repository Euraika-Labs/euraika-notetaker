import { transcriptSpeaker } from './transcript'
import { tidyCitations } from './citations'
/**
 * Notes out of Euraika-Notetaker: plain text and simple HTML for the clipboard (Gmail, Docs and Slack paste them cleanly), and a
 * Markdown file with the notes and the transcript. Built from the same document the editor uses (markdown.ts), so
 * what is copied is what is shown. The person's own words keep their text, not their styling.
 */
import { language, t } from './i18n'
import { projectWebsite } from './project'
import { docToMd, escapeText, mdToDoc, type PMNode } from './markdown'
import { clock, joinSaid, turns } from './transcript'
import type { Meeting, NoteStatus, Segment } from './types'

const kids = (n: PMNode) => n.content ?? []
const isList = (n: PMNode) => n.type === 'bulletList' || n.type === 'orderedList'
/** only web and mail links travel; anything else (javascript:) is just its text */
const safeHref = (h: string) => /^(https?:|mailto:)/i.test(h)

// ---------- plain text ----------

function inlineText(nodes: PMNode[]): string {
  return nodes.map((n) => {
    const href = n.marks?.find((m) => m.type === 'link')
    const text = n.text ?? ''
    return href && href.type === 'link' && safeHref(href.attrs.href) && href.attrs.href !== text ? `${text} (${href.attrs.href})` : text
  }).join('')
}

function listText(list: PMNode, depth: number, out: string[]) {
  let n = Number(list.attrs?.start ?? 1)
  for (const li of kids(list)) {
    const [first, ...rest] = kids(li)
    const mark = list.type === 'orderedList' ? `${n++}.` : '•'
    out.push(`${'  '.repeat(depth)}${mark} ${first?.type === 'paragraph' ? inlineText(kids(first)) : ''}`)
    for (const c of first?.type === 'paragraph' ? rest : kids(li)) {
      if (isList(c)) listText(c, depth + 1, out)
      else if (c.type === 'paragraph') out.push(`${'  '.repeat(depth + 1)}${inlineText(kids(c))}`)
    }
  }
}

function docText(doc: PMNode): string {
  const out: string[] = []
  for (const b of kids(doc)) {
    if (isList(b)) listText(b, 0, out)
    else out.push(inlineText(kids(b)))
  }
  return out.join('\n').replace(/\s+$/, '')
}

/** Notes as plain text: bullets as •, headings on their own lines, bold and the person's marks left as plain words */
export const toPlainText = (md: string): string => docText(mdToDoc(md))

// ---------- HTML ----------

const esc = (s: string) => s.replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;')

function inlineHtml(nodes: PMNode[]): string {
  return nodes.map((n) => {
    let s = esc(n.text ?? '')
    for (const m of n.marks ?? []) {
      if (m.type === 'bold') s = `<strong>${s}</strong>`
      else if (m.type === 'italic') s = `<em>${s}</em>`
      else if (m.type === 'link' && safeHref(m.attrs.href)) s = `<a href="${esc(m.attrs.href)}">${s}</a>`
    }
    return s
  }).join('')
}

function listHtml(list: PMNode): string {
  const tag = list.type === 'orderedList' ? 'ol' : 'ul'
  const start = tag === 'ol' && Number(list.attrs?.start ?? 1) !== 1 ? ` start="${Number(list.attrs?.start)}"` : ''
  const items = kids(list).map((li) => {
    const [first, ...rest] = kids(li)
    const head = first?.type === 'paragraph' ? inlineHtml(kids(first)) : ''
    const tail = (first?.type === 'paragraph' ? rest : kids(li)).map((c) => (isList(c) ? listHtml(c) : c.type === 'paragraph' ? `<p>${inlineHtml(kids(c))}</p>` : '')).join('')
    return `<li>${head}${tail}</li>`
  })
  return `<${tag}${start}>${items.join('')}</${tag}>`
}

function docHtml(doc: PMNode): string {
  return kids(doc).map((b) => {
    if (isList(b)) return listHtml(b)
    // blank lines only separate paragraphs, and an empty heading is nothing
    const inner = inlineHtml(kids(b))
    if (!inner) return ''
    if (b.type === 'heading') { const h = Number(b.attrs?.level) >= 3 ? 'h3' : 'h2'; return `<${h}>${inner}</${h}>` }
    return `<p>${inner}</p>`
  }).join('')
}

const recordedWith = (app: string) => t('Recorded with {app}', { app })
const siteName = new URL(projectWebsite).hostname

/** What goes on the clipboard for these notes: both formats, so the place pasted into takes the one it likes */
export function toClipboard(md: string, includeCredit = false): { text: string; html: string } {
  const doc = mdToDoc(md)
  const text = docText(doc), html = docHtml(doc)
  if (!includeCredit || !text.trim()) return { text, html }
  const link = `<a href="${projectWebsite}" style="color:inherit">Euraika-Notetaker</a>`
  return {
    text: `${text}\n\n${recordedWith('Euraika-Notetaker')} · ${siteName}`,
    html: `${html}<p style="margin:1em 0 0;color:#767676"><small>${recordedWith(link)} · ${siteName}</small></p>`,
  }
}

/** The question is literal user text; only the answer is Markdown. Citation numbers stay in Euraika-Notetaker. */
export function questionAnswerClipboard(question: string, answer: string): { text: string; html: string } {
  const body = toClipboard(tidyCitations(answer, []))
  return { text: `${question}\n\n${body.text}`, html: `<p style="white-space:pre-wrap">${esc(question)}</p>${body.html}` }
}

/** The same for a transcript */
export function transcriptClipboard(lines: Segment[]): { text: string; html: string } {
  const doc = transcriptDoc(lines)
  return { text: docText(doc), html: docHtml(doc) }
}

// ---------- transcript ----------

/** Who said a line: You on the mic; on the other side the name the call showed, Them when it showed none */
export const whoSaid = transcriptSpeaker

const text = (s: string, bold = false): PMNode => (bold ? { type: 'text', text: s, marks: [{ type: 'bold' }] } : { type: 'text', text: s })
const para = (...content: PMNode[]): PMNode => (content.length ? { type: 'paragraph', content } : { type: 'paragraph' })

/** A transcript as a document: a bold name and time, then what they said, a blank line between turns */
export function transcriptDoc(lines: Segment[], o: { gap?: boolean } = {}): PMNode {
  const content: PMNode[] = []
  for (const turn of turns([...lines].sort((a, b) => a.startMs - b.startMs))) {
    if (content.length) content.push(para())
    content.push(para(text(whoSaid(turn[0]), true), text(` (${clock(turn[0].startMs)})`)))
    // in the file a blank line keeps viewers from running the name into the words
    if (o.gap) content.push(para())
    content.push(para(text(joinSaid(turn.map((l) => l.text)))))
  }
  return { type: 'doc', content: content.length ? content : [para()] }
}

// ---------- file ----------

/** The Markdown file: title, date and a link to Euraika-Notetaker, people, a line of its own when given (links to the recording), the notes (and the person's own under them when given), then the transcript with names */
export function toMarkdownFile(meeting: Meeting, notes: string, segments: Segment[], includeCredit = true, myNotes = '', line = ''): string {
  const when = new Date(meeting.startedAt).toLocaleString(language(), { dateStyle: 'long', timeStyle: 'short' })
  const title = meeting.title.replace(/\s+/g, ' ').trim()
  // a small credit on the date line: whoever the file is shared with can find the app
  const dateLine = includeCredit ? `${when} · ${recordedWith(`[Euraika-Notetaker](${projectWebsite})`)}` : when
  const head = [`# ${escapeText(title)}`, '', dateLine]
  const people = meeting.attendees.map((a) => a.name.trim()).filter(Boolean)
  if (people.length) head.push('', t('With: {names}', { names: people.join(', ') }))
  if (line) head.push('', line)
  const body = notes.replace(/<\/?mine>/g, '').trim()
  const out = [head.join('\n')]
  if (body) out.push(body)
  if (myNotes.trim()) out.push(`## ${t('My notes')}\n\n${myNotes.trim()}`)
  if (segments.length) out.push(`## ${t('Transcript')}\n\n${docToMd(transcriptDoc(segments, { gap: true }))}`)
  return out.join('\n\n') + '\n'
}

/** "<title> <day>.md" with nothing a file name cannot hold; never a hidden file or a very long one */
export function fileNameFor(title: string, startedAt: number): string {
  const d = new Date(startedAt)
  const day = `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`
  const clean = title.replace(/[\\/:*?"<>|\u0000-\u001f]/g, ' ').replace(/\s+/g, ' ').trim().replace(/^\.+|\.+$/g, '').trim()
  // cut by whole characters, never through an emoji
  const short = Array.from(clean).slice(0, 80).join('').trim()
  return `${short || t('Meeting')} ${day}.md`
}

/**
 * What copy and export take, so it is what the person is looking at: the Enhanced tab while the notes are still
 * being written copies nothing (writing). A failed rewrite keeps the previous Enhanced result available;
 * without one (or when nothing was said), My notes go instead and the person is told (fellBack).
 */
export function shareTarget(shown: 'mine' | 'enhanced', status: NoteStatus, hasEnhanced = false): { side: 'mine' | 'enhanced'; writing: boolean; fellBack: boolean } {
  if (shown === 'mine') return { side: 'mine', writing: false, fellBack: false }
  if (status === 'waiting' || status === 'writing') return { side: 'enhanced', writing: true, fellBack: false }
  if ((status === 'failed' && !hasEnhanced) || status === 'empty') return { side: 'mine', writing: false, fellBack: true }
  return { side: 'enhanced', writing: false, fellBack: false }
}

// ---------- more formats ----------

const shown = (segments: Segment[]) => segments.filter((s) => !s.hidden && s.text.trim()).sort((a, b) => a.startMs - b.startMs)
const stamp = (ms: number, sep: ',' | '.') => {
  const n = Math.max(0, Math.round(ms)), p = (v: number, w = 2) => String(v).padStart(w, '0')
  return `${p(Math.floor(n / 3_600_000))}:${p(Math.floor(n / 60_000) % 60)}:${p(Math.floor(n / 1000) % 60)}${sep}${p(n % 1000, 3)}`
}
const oneLine = (s: string) => s.replace(/\s*\n\s*/g, ' ').trim()
const cue = (s: Segment, sep: ',' | '.') => `${stamp(s.startMs, sep)} --> ${stamp(Math.max(s.endMs, s.startMs + 1), sep)}\n${whoSaid(s)}: ${oneLine(s.text)}`

/** SubRip subtitles: one numbered cue per line said, with who said it */
export const toSrt = (segments: Segment[]): string => shown(segments).map((s, i) => `${i + 1}\n${cue(s, ',')}`).join('\n\n') + '\n'
/** WebVTT subtitles, the same cues with dots in the times */
export const toVtt = (segments: Segment[]): string => `WEBVTT\n\n${shown(segments).map((s) => cue(s, '.')).join('\n\n')}\n`
/** One line per thing said: "[0:12] You: …" */
export const toPlainTranscript = (segments: Segment[]): string => shown(segments).map((s) => `[${clock(s.startMs)}] ${whoSaid(s)}: ${oneLine(s.text)}`).join('\n') + '\n'

/** A whole page for the print-to-PDF window: title, date, people, notes, transcript. Escaped throughout, and nothing may load or run. */
export function toPrintableHtml(meeting: Meeting, notesMd: string, segments: Segment[], credit = true): string {
  const when = new Date(meeting.startedAt).toLocaleString(language(), { dateStyle: 'long', timeStyle: 'short' })
  const people = meeting.attendees.map((a) => a.name.trim()).filter(Boolean)
  const notes = docHtml(mdToDoc(notesMd.replace(/<\/?mine>/g, '')))
  const lines = shown(segments).map((s) => `<p><strong>${esc(whoSaid(s))}</strong> <small>(${clock(s.startMs)})</small><br>${esc(s.text)}</p>`).join('')
  const title = esc(meeting.title.replace(/\s+/g, ' ').trim() || t('Meeting'))
  return `<!doctype html><html><head><meta charset="utf-8"><meta http-equiv="Content-Security-Policy" content="default-src 'none'; style-src 'unsafe-inline'"><title>${title}</title>`
    + `<style>body{font:13px/1.5 -apple-system,"Segoe UI",sans-serif;color:#111;margin:0}h1{font-size:22px;margin:0 0 4px}h2{font-size:16px;margin:1.4em 0 .4em}h3{font-size:14px}small,.meta{color:#666}p{margin:.5em 0}</style></head>`
    + `<body><h1>${title}</h1><div class="meta">${esc(when)}${people.length ? ` · ${esc(t('With: {names}', { names: people.join(', ') }))}` : ''}</div>`
    + `${notes}${lines ? `<h2>${esc(t('Transcript'))}</h2>${lines}` : ''}`
    + `${credit ? `<p class="meta"><small>${esc(recordedWith('Euraika-Notetaker'))} · ${esc(siteName)}</small></p>` : ''}</body></html>`
}

/** A new mail with the notes in it. Long notes are cut: mail apps refuse very long links. */
export function mailtoUrl(meeting: Meeting, notesMd: string): string {
  const MAX = 1500
  let body = toPlainText(notesMd.replace(/<\/?mine>/g, ''))
  if (body.length > MAX) body = `${Array.from(body).slice(0, MAX).join('').trimEnd()}…`
  return `mailto:?subject=${encodeURIComponent(meeting.title.replace(/\s+/g, ' ').trim())}&body=${encodeURIComponent(body)}`
}
