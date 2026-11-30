import { AUDIO_SPEAKER } from '../../shared/audioUpload'
import { carried } from './assign'
import { clusterVoices } from './cluster'
import { RATE, windowsOf, type Engine } from './run'

/**
 * Experimental: speaker labels while a meeting records. The plain steps, shared by the main process (liveHook.ts) and
 * the utility process (liveWorker.ts). Every pass looks only at the other side's new lines, keeps one embedding per
 * line so nothing is worked out twice, groups all of them again, and keeps each voice's number from pass to pass.
 * The labels are provisional: the pass after the meeting (index.ts) goes over the whole recording and replaces them.
 */

/** how much of the other side's audio is kept to cut new lines from; a line older than this by the time it is looked at stays unlabelled */
export const KEEP_S = 180
/** a line shorter than this is too little voice to judge during the call */
export const LIVE_MIN_MS = 1500
/** at most this many windows of a line are listened to: a long monologue costs no more than a short answer */
const MAX_WINDOWS = 6
const WIN_S = 1.5
/** the groups are built from at most this many lines (the rest join the nearest), so a pass stays well under a second of grouping */
export const LIVE_MAX_POINTS = 300
/** a pass is skipped while transcription has more than this much audio waiting: it comes first */
export const LIVE_BACKLOG_MS = 10_000

export type LiveLine = { id: number; startMs: number; endMs: number; speaker: string | null }

/** The last KEEP_S seconds of one track (16 kHz mono, on meeting time), to cut lines from */
export class RecentAudio {
  private buf: Float32Array
  /** meeting time of buf[0], in samples; filled: how much of buf holds audio */
  private from = 0
  private filled = 0
  constructor(seconds = KEEP_S) { this.buf = new Float32Array(Math.round(seconds * RATE)) }
  push(ms: number, samples: Float32Array) {
    const at = Math.round((ms / 1000) * RATE)
    // a jump in time (a pause, a restart, audio arriving out of order): start over rather than misplace it
    if (this.filled && (at < this.from + this.filled - RATE || at > this.from + this.filled + RATE)) this.filled = 0
    if (!this.filled) this.from = at
    // a little late or early: silence fills a small gap and an overlap is dropped, so every sample stays on its time
    const gap = at - (this.from + this.filled)
    if (gap > 0) this.append(new Float32Array(gap))
    this.append(gap < 0 ? samples.subarray(Math.min(samples.length, -gap)) : samples)
  }
  private append(samples: Float32Array) {
    const cap = this.buf.length
    const x = samples.length > cap ? samples.subarray(samples.length - cap) : samples
    if (samples.length > cap) { this.from += this.filled + samples.length - cap; this.filled = 0 }
    const over = this.filled + x.length - cap
    if (over > 0) { this.buf.copyWithin(0, over, this.filled); this.filled -= over; this.from += over }
    this.buf.set(x, this.filled)
    this.filled += x.length
  }
  /** the audio of a stretch, copied; null unless all of it is still here */
  slice(startMs: number, endMs: number): Float32Array | null {
    const a = Math.round((startMs / 1000) * RATE) - this.from, b = Math.round((endMs / 1000) * RATE) - this.from
    if (a < 0 || b > this.filled || b <= a) return null
    return this.buf.slice(a, b)
  }
}

/** One vector for a line: its windows' voices, averaged. Long lines are sampled evenly */
export function embedLine(samples: Float32Array, engine: Engine): Float32Array | null {
  const seconds = samples.length / RATE
  let starts = windowsOf(0, seconds)
  if (starts.length > MAX_WINDOWS) starts = Array.from({ length: MAX_WINDOWS }, (_, i) => starts[Math.floor((i * starts.length) / MAX_WINDOWS)])
  let sum: Float32Array | null = null
  for (const a of starts) {
    const e = engine.embed(samples.subarray(Math.floor(a * RATE), Math.floor(Math.min(seconds, a + WIN_S) * RATE)))
    const n = Math.hypot(...e) || 1
    sum ??= new Float32Array(e.length)
    for (let i = 0; i < e.length; i++) sum[i] += e[i] / n
  }
  return sum
}

/** The meeting's lines heard so far, one embedding each, never worked out twice */
export class LineVoices {
  private byLine = new Map<number, Float32Array>()
  get size() { return this.byLine.size }
  has(id: number) { return this.byLine.has(id) }
  /** embeds the lines not heard yet; returns how many were new */
  add(clips: Array<{ id: number; samples: Float32Array }>, engine: Engine): number {
    let added = 0
    for (const c of clips) {
      if (this.byLine.has(c.id)) continue
      const e = embedLine(c.samples, engine)
      if (e) { this.byLine.set(c.id, e); added++ }
    }
    return added
  }
  /** every line heard so far put into voices: [line id, voice] and how many voices */
  group(): { voices: number; lines: Array<[number, number]> } {
    const ids = [...this.byLine.keys()]
    const { count, labels } = clusterVoices(ids.map(id => this.byLine.get(id)!), undefined, LIVE_MAX_POINTS)
    return { voices: count, lines: ids.map((id, i) => [id, labels[i]]) }
  }
}

/** The lines to send for listening: the other side's, long enough, not sent before, their audio still here */
export function newClips(lines: LiveLine[], sent: Set<number>, audio: RecentAudio): Array<{ id: number; samples: Float32Array }> {
  const out: Array<{ id: number; samples: Float32Array }> = []
  for (const l of lines) {
    if (sent.has(l.id) || l.endMs - l.startMs < LIVE_MIN_MS) continue
    const samples = audio.slice(l.startMs, l.endMs)
    if (samples) out.push({ id: l.id, samples })
  }
  return out
}

/** Why a pass is not run now, or null when it may */
export function skipReason(o: { running: boolean; backlogMs: number; clips: number }): string | null {
  if (o.running) return 'the pass before is still running'
  if (o.backlogMs > LIVE_BACKLOG_MS) return `transcription is ${Math.round(o.backlogMs / 1000)} s behind`
  if (!o.clips) return 'no new lines long enough'
  return null
}

/**
 * A number for each voice that stays the same from pass to pass. A voice keeps the number most of its lines had;
 * a new voice takes the next one, in the order they were first heard, so Speaker 1 is whoever spoke first.
 * numbers: line id → the number it had (changed in place for the lines given). next: the next free number.
 */
export function stableNumbers(grouped: Array<[number, number]>, numbers: Map<number, number>, startOf: (id: number) => number, next: number): { numberOf: Map<number, number>; next: number } {
  const voices = [...new Set(grouped.map(([, v]) => v))]
  // how many of each voice's lines had each number
  const votes = new Map<number, Map<number, number>>()
  const first = new Map<number, number>()
  for (const [id, v] of grouped) {
    first.set(v, Math.min(first.get(v) ?? Infinity, startOf(id)))
    const n = numbers.get(id)
    if (n == null) continue
    const m = votes.get(v) ?? new Map<number, number>()
    m.set(n, (m.get(n) ?? 0) + 1)
    votes.set(v, m)
  }
  // the strongest claims first; each number goes to one voice
  const claims = [...votes].flatMap(([v, m]) => [...m].map(([n, c]) => ({ v, n, c }))).sort((a, b) => b.c - a.c || a.n - b.n)
  const numberOf = new Map<number, number>(), taken = new Set<number>()
  for (const { v, n } of claims) {
    if (numberOf.has(v) || taken.has(n)) continue
    numberOf.set(v, n); taken.add(n)
  }
  for (const v of voices.filter(v => !numberOf.has(v)).sort((a, b) => first.get(a)! - first.get(b)!)) numberOf.set(v, next++)
  for (const [id, v] of grouped) numbers.set(id, numberOf.get(v)!)
  return { numberOf, next }
}

const open = (speaker: string | null) => speaker === null || speaker === AUDIO_SPEAKER

/**
 * The labels to write after a pass. Only lines with no name, or still carrying the label an earlier pass gave them
 * (provisional: line id → that label): a name from the call app or one the person set is never touched. A voice whose
 * named lines are surely one person (assign.ts carried) gives its unnamed lines that name instead of a number.
 * One voice and nobody named: nothing to tell apart yet.
 */
export function liveLabels(lines: LiveLine[], grouped: Array<[number, number]>, voices: number, numberOf: Map<number, number>, provisional: Map<number, string>): Array<{ id: number; speaker: string }> {
  const voiceOf = new Map(grouped)
  const ours = (l: LiveLine) => open(l.speaker) || provisional.get(l.id) === l.speaker
  const said = new Map<number, Map<string, number>>()
  for (const l of lines) {
    const v = voiceOf.get(l.id)
    if (v == null || ours(l)) continue
    const m = said.get(v) ?? new Map<string, number>()
    m.set(l.speaker!, (m.get(l.speaker!) ?? 0) + 1)
    said.set(v, m)
  }
  const nameOf = new Map<number, string>()
  for (const [v, m] of said) { const name = carried(m); if (name) nameOf.set(v, name) }
  if (voices <= 1 && nameOf.size === 0) return []
  const out: Array<{ id: number; speaker: string }> = []
  for (const l of lines) {
    const v = voiceOf.get(l.id)
    if (v == null || !ours(l)) continue
    const speaker = nameOf.get(v) ?? `Speaker ${numberOf.get(v)}`
    if (speaker !== l.speaker) out.push({ id: l.id, speaker })
  }
  return out
}

/**
 * The meeting stopped: what to put back before the pass after the meeting. Labels a live pass gave and nobody changed
 * are taken off (null), so that pass names those lines afresh; a name the person set during the call (fixed) is put
 * back wherever something else has since been written over it.
 */
export function afterCall(lines: LiveLine[], provisional: Map<number, string>, fixed: Map<number, string>): Array<{ id: number; speaker: string | null }> {
  const out: Array<{ id: number; speaker: string | null }> = []
  for (const l of lines) {
    const theirs = fixed.get(l.id)
    if (theirs !== undefined) { if (l.speaker !== theirs) out.push({ id: l.id, speaker: theirs }) }
    else if (l.speaker !== null && provisional.get(l.id) === l.speaker) out.push({ id: l.id, speaker: null })
  }
  return out
}

/** The lines whose speaker the person just changed (before and after their change), to remember as theirs */
export function fixedBy(before: LiveLine[], after: LiveLine[]): Array<[number, string]> {
  const was = new Map(before.map(l => [l.id, l.speaker]))
  return after.flatMap(l => (l.speaker !== null && was.has(l.id) && was.get(l.id) !== l.speaker ? [[l.id, l.speaker] as [number, string]] : []))
}
