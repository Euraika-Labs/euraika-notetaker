/**
 * The file "Share with Chatioo" saves: only the parts the person ticked, as plain text, and nothing else. No audio, no
 * private notes (the <mine> words), no title, date, people or paths. Chatioo reads it, asks which meeting it belongs to
 * and asks for approval again there.
 */
import { toPlainText, toPlainTranscript } from './exportNotes'
import type { Segment } from './types'

export const CHATIOO_PARTS = ['summary', 'decisions', 'actions', 'transcript'] as const
export type ChatiooPart = (typeof CHATIOO_PARTS)[number]
export type ChatiooParts = Partial<Record<ChatiooPart, string>>
export const CHATIOO_SUFFIX = '.chatioo.json'
export const CHATIOO_MAX_BYTES = 5_000_000

const DECISIONS = /^(?:key\s+)?decisions?\b|^besluiten\b|^beslissingen\b/i
// the person's own notes and the transcript have their own place; a heading for either, and what is under it, never goes in the summary
const OWN = /^(?:my|private)\s+notes?\b|^mijn\s+notities\b|^priv[eé]\s*notities\b/i
const TRANSCRIPT = /^(?:full\s+)?transcript(?:ion|ie)?\b/i
const ACTIONS = /^(?:next\s+steps?|action\s+items?|follow[\s-]?ups?|tasks?|to[\s-]?dos?|actiepunten|vervolgstappen)\b/i

/** every <mine> opened is closed before the next opens; anything else (a stray, a nested or a half-written tag) cannot be trusted to hide the private words */
const wellMarked = (md: string) => {
  let open = false
  for (const m of md.matchAll(/<\s*(\/?)\s*mine\b[^>]*>?/gi)) {
    if (!/^<mine>$|^<\/mine>$/.test(m[0])) return false
    if ((m[1] === '/') !== open) return false
    open = m[1] !== '/'
  }
  return !open
}

/** the parts there is something to share for; the summary and what comes out of it come from the enhanced notes only */
export function chatiooParts(enhanced: string | null, segments: Segment[]): ChatiooParts {
  const out: Record<string, string[]> = { summary: [], decisions: [], actions: [] }
  // notes that cannot be told from the private words are not shared at all; the transcript still can be
  const notes = enhanced != null && wellMarked(enhanced) ? enhanced : ''
  // the person's own words stay private; a bullet left empty by that goes with them
  const md = notes.replace(/<mine>[\s\S]*?<\/mine>/g, '').split(/\r?\n/).filter((l) => !/^\s*(?:[-*+]|\d+[.)])\s*$/.test(l))
  let into = 'summary'
  // a skipped section ends at the next heading that is not below it
  let skipping = 0
  for (const line of md) {
    const heading = line.match(/^\s*(#{1,6})\s+(.*)$/)
    if (heading) {
      const h = heading[2].replace(/[*_`]/g, '').trim()
      const level = heading[1].length
      if (skipping && level <= skipping) skipping = 0
      if (!skipping && (OWN.test(h) || TRANSCRIPT.test(h))) skipping = level
      if (skipping) continue
      into = DECISIONS.test(h) ? 'decisions' : ACTIONS.test(h) ? 'actions' : 'summary'
      // a heading names the topic of the summary; for the other two parts the part says it already
      if (into !== 'summary') continue
    }
    if (!skipping) out[into].push(line)
  }
  const parts: ChatiooParts = {}
  for (const k of ['summary', 'decisions', 'actions'] as const) {
    const text = toPlainText(out[k].join('\n')).trim()
    if (text) parts[k] = text
  }
  const transcript = toPlainTranscript(segments).trim()
  if (transcript) parts.transcript = transcript
  return parts
}

/** the file for the chosen parts; nothing when none of them has text, 'toolarge' when it would pass the limit */
export function chatiooFile(parts: ChatiooParts, chosen: unknown): string | 'nothing' | 'toolarge' {
  const sections: ChatiooParts = {}
  for (const k of CHATIOO_PARTS) if (Array.isArray(chosen) && chosen.includes(k) && parts[k]) sections[k] = parts[k]
  if (!Object.keys(sections).length) return 'nothing'
  const json = JSON.stringify({ format: 'chatioo-meeting-notes', version: 1, sections })
  return Buffer.byteLength(json, 'utf8') > CHATIOO_MAX_BYTES ? 'toolarge' : json
}
