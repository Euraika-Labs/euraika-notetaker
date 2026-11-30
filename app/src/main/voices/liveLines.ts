import { clusterVoices } from './cluster'
import { RATE, windowsOf, type Engine } from './run'

/**
 * The listening half of the experimental live labels, for the utility process (liveWorker.ts): one embedding per
 * line, kept so nothing is worked out twice, and all of them grouped again each pass.
 */

/** at most this many windows of a line are listened to: a long monologue costs no more than a short answer */
const MAX_WINDOWS = 6
const WIN_S = 1.5
/** the groups are built from at most this many lines (the rest join the nearest), so a pass stays well under a second of grouping */
export const LIVE_MAX_POINTS = 300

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
