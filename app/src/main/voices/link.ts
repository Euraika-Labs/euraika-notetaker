/**
 * Groups the lines of a room recording into voices, for the microphone's track (run.ts): each line has one embedding
 * (its windows averaged), lines are joined by average linkage while two groups are alike enough, and a group with
 * too little speech to be someone goes to the nearest one that has enough.
 *
 * The spectral grouping in cluster.ts was measured on a call and stays for the other side of calls. On laptop
 * microphone recordings of a room it gave a different answer for the same meeting cut at different lengths (two
 * voices at 4 minutes, one at 6, two at 12), and several voices from a handful of lines. Measured on those recordings
 * (TitaNet): two lines of one voice are 0.45 alike in the middle, two of different voices 0.0 to 0.1; this grouping
 * found the same two voices at every length from 2 minutes on, with any threshold from 0.2 to 0.4.
 */

/** two groups are joined while their lines are this alike on average */
export const ALIKE = 0.35
/** a voice is someone only with this much speech, over at least this many lines: less is noise, a cough, or a line with two people in it */
export const VOICE_MIN_MS = 8000
export const VOICE_MIN_LINES = 2
/** voices whose centres are this close are one person after all (two samples of one voice: 0.55 and up; two people: about 0.15) */
export const SAME_VOICE = 0.55
/** lines this long or longer carry a clear enough voice to build the groups from; shorter ones take the nearest */
const BUILD_MS = 2000
/** past this many such lines the groups are built from an even sample (joining grows with the cube) */
const MAX_BUILD = 500

export type Heard = { /** how long the line is */ ms: number; /** its embedding, any length */ emb: ArrayLike<number> }

const unit = (v: ArrayLike<number>): Float64Array => { let n = 0; for (let i = 0; i < v.length; i++) n += v[i] * v[i]; n = Math.sqrt(n) || 1; return Float64Array.from(v, x => x / n) }
const dot = (a: ArrayLike<number>, b: ArrayLike<number>) => { let s = 0; for (let i = 0; i < a.length; i++) s += a[i] * b[i]; return s }

/**
 * Voices with too little speech to be someone are put with the nearest voice that has enough; with none that has,
 * everything is one voice: a wrong extra speaker is worse than one too few (two lines once came out as five
 * speakers). lines: each line's voice, length and embedding. Returns each line's voice (0 = the one heard most) and
 * how many there are.
 */
export function foldSmall(lines: Array<Heard & { voice: number }>): { voices: number[]; count: number } {
  if (!lines.length) return { voices: [], count: 0 }
  const heard = new Map<number, { ms: number; lines: number; sum: Float64Array }>()
  for (const l of lines) {
    const h = heard.get(l.voice) ?? { ms: 0, lines: 0, sum: new Float64Array(l.emb.length) }
    const e = unit(l.emb)
    h.ms += l.ms; h.lines++
    for (let i = 0; i < e.length; i++) h.sum[i] += e[i]
    heard.set(l.voice, h)
  }
  let real = [...heard].filter(([, h]) => h.ms >= VOICE_MIN_MS && h.lines >= VOICE_MIN_LINES).map(([v]) => v)
  if (!real.length) return { voices: lines.map(() => 0), count: 1 }
  // then voices that sound alike are one: the one heard less joins the other
  const into = new Map(real.map(v => [v, v]))
  for (let again = true; again;) {
    again = false
    for (const a of real) for (const b of real) {
      if (a >= b || dot(unit(heard.get(a)!.sum), unit(heard.get(b)!.sum)) < SAME_VOICE) continue
      const [keep, gone] = heard.get(a)!.ms >= heard.get(b)!.ms ? [a, b] : [b, a]
      const k = heard.get(keep)!, g = heard.get(gone)!
      k.ms += g.ms; k.lines += g.lines
      for (let i = 0; i < k.sum.length; i++) k.sum[i] += g.sum[i]
      for (const [v, t] of into) if (t === gone) into.set(v, keep)
      real = real.filter(v => v !== gone)
      again = true
      break
    }
  }
  real.sort((a, b) => heard.get(b)!.ms - heard.get(a)!.ms)
  const centres = real.map(v => unit(heard.get(v)!.sum))
  const voices = lines.map(l => {
    const mine = into.get(l.voice)
    if (mine !== undefined) return real.indexOf(mine)
    const e = unit(l.emb)
    let best = 0
    centres.forEach((c, i) => { if (dot(e, c) > dot(e, centres[best])) best = i })
    return best
  })
  return { voices, count: real.length }
}

/** Each line's voice (0 = the one heard most) and how many voices there are */
export function linkVoices(lines: Heard[]): { voices: number[]; count: number } {
  if (!lines.length) return { voices: [], count: 0 }
  const e = lines.map(l => unit(l.emb))
  let build = lines.flatMap((l, i) => (l.ms >= BUILD_MS ? [i] : []))
  if (build.length > MAX_BUILD) { const step = build.length / MAX_BUILD, all = build; build = Array.from({ length: MAX_BUILD }, (_, i) => all[Math.floor(i * step)]) }
  // nothing long enough to go by: one voice
  if (build.length < 2) return { voices: lines.map(() => 0), count: 1 }

  // average linkage: sim[a][b] is the sum of every pair's likeness between groups a and b
  const n = build.length
  const sim = build.map(a => Float64Array.from(build, b => dot(e[a], e[b])))
  const size = new Array<number>(n).fill(1), group = build.map((_, i) => i), alive = new Array<boolean>(n).fill(true)
  for (;;) {
    let best = -Infinity, x = -1, y = -1
    for (let a = 0; a < n; a++) if (alive[a]) for (let b = a + 1; b < n; b++) if (alive[b]) {
      const s = sim[a][b] / (size[a] * size[b])
      if (s > best) { best = s; x = a; y = b }
    }
    if (x < 0 || best < ALIKE) break
    for (let c = 0; c < n; c++) { sim[x][c] += sim[y][c]; sim[c][x] = sim[x][c] }
    size[x] += size[y]; alive[y] = false
    for (let i = 0; i < n; i++) if (group[i] === y) group[i] = x
  }
  // every other line (short, or left out of the sample) is a voice of its own with no weight: it takes the nearest
  const voiceOf = new Map(build.map((line, i) => [line, group[i]]))
  return foldSmall(lines.map((l, i) => (voiceOf.has(i) ? { ...l, voice: voiceOf.get(i)! } : { ms: 0, emb: l.emb, voice: -1 - i })))
}
