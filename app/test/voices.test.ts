import { describe, expect, it } from 'vitest'
import { clusterVoices, kmeans } from '../src/main/voices/cluster'
import { nameVoices, voiceOfLines, type NamedLine } from '../src/main/voices/assign'
import { voiceTurns, RATE, type Engine } from '../src/main/voices/run'
import { foldSmall, linkVoices, VOICE_MIN_MS } from '../src/main/voices/link'
import type { VoiceTurn } from '../src/main/voices/run'

/** a seeded stand-in for a voice: embeddings scattered around a direction of its own */
function voices(sizes: number[], spread = 0.35, dim = 64, seed = 7) {
  let s = seed
  const rnd = () => { s = (s * 1664525 + 1013904223) >>> 0; return s / 2 ** 32 - 0.5 }
  const centres = sizes.map(() => Array.from({ length: dim }, rnd))
  const emb: number[][] = [], truth: number[] = []
  sizes.forEach((n, v) => { for (let i = 0; i < n; i++) { emb.push(centres[v].map(c => c + rnd() * spread)); truth.push(v) } })
  return { emb, truth }
}
/** the same grouping, whatever numbers the groups got */
const sameGroups = (a: number[], b: number[]) => a.every((x, i) => a.every((y, j) => (x === y) === (b[i] === b[j])))

describe('clusterVoices', () => {
  it('finds how many voices there are without being told, and who is who', () => {
    for (const sizes of [[80, 60], [90, 70, 50], [60, 60, 50, 40, 30]]) {
      const { emb, truth } = voices(sizes)
      const r = clusterVoices(emb)
      expect(r.count).toBe(sizes.length)
      expect(sameGroups(r.labels, truth)).toBe(true)
    }
  })
  it('keeps one voice one speaker: the eigengap always offers two, alike groups are merged', () => {
    const { emb } = voices([150])
    expect(clusterVoices(emb).count).toBe(1)
  })
  it('numbers the voices by how much they are heard, the most first', () => {
    const { emb, truth } = voices([30, 120, 60])
    const r = clusterVoices(emb)
    expect(r.labels[truth.indexOf(1)]).toBe(0)
    expect(r.labels[truth.indexOf(2)]).toBe(1)
    expect(r.labels[truth.indexOf(0)]).toBe(2)
  })
  it('builds the groups from the anchors and puts everything else with the nearest', () => {
    const { emb, truth } = voices([70, 70])
    const anchors = emb.map((_, i) => i).filter(i => i % 3 !== 0)
    expect(sameGroups(clusterVoices(emb, anchors).labels, truth)).toBe(true)
  })
  it('comes out the same each time', () => {
    const { emb } = voices([50, 40, 30])
    expect(clusterVoices(emb)).toEqual(clusterVoices(emb))
  })
  it('handles nothing and almost nothing', () => {
    expect(clusterVoices([])).toEqual({ count: 0, labels: [] })
    expect(clusterVoices([[1, 0], [0.9, 0.1]]).count).toBe(1)
  })
})

describe('kmeans', () => {
  it('splits plainly separate points', () => {
    const labels = kmeans([[0, 0], [0, 1], [10, 10], [10, 11]], 2)
    expect(labels[0]).toBe(labels[1]); expect(labels[2]).toBe(labels[3]); expect(labels[0]).not.toBe(labels[2])
  })
})

const line = (id: number, startMs: number, endMs: number, speaker: string | null = null): NamedLine => ({ id, startMs, endMs, speaker })
const turn = (startMs: number, endMs: number, voice: number): VoiceTurn => ({ startMs, endMs, voice })

describe('voiceOfLines', () => {
  it('gives each line the voice heard most over it, and none where no turn covers it', () => {
    const v = voiceOfLines([line(1, 0, 1000), line(2, 1000, 3000), line(3, 9000, 9500)], [turn(0, 1200, 0), turn(1200, 3000, 1)])
    expect([...v]).toEqual([[1, 0], [2, 1], [3, null]])
  })
})

describe('nameVoices', () => {
  const turns = [turn(0, 10_000, 0), turn(10_000, 20_000, 1), turn(20_000, 30_000, 0), turn(30_000, 40_000, 2)]
  const lines = [line(1, 0, 4000), line(2, 5000, 9000), line(3, 11_000, 19_000), line(4, 21_000, 29_000), line(5, 31_000, 39_000)]

  it('labels the voices Speaker 1, 2, 3, the one heard most first', () => {
    expect(nameVoices(lines, turns, 3)).toEqual([
      { id: 1, speaker: 'Speaker 1' }, { id: 2, speaker: 'Speaker 1' }, { id: 3, speaker: 'Speaker 2' },
      { id: 4, speaker: 'Speaker 1' }, { id: 5, speaker: 'Speaker 3' },
    ])
  })
  it('never changes a line that has a name: the call app\'s, an earlier label, or the person\'s own', () => {
    const named = nameVoices([{ ...lines[0], speaker: 'Ahmed' }, ...lines.slice(1)], turns, 3)
    expect(named.find(n => n.id === 1)).toBeUndefined()
  })
  it('carries a name over to the rest of its voice when most of that voice\'s named lines have it', () => {
    const t = [turn(0, 100_000, 0), turn(100_000, 200_000, 1)]
    const ls = [...[0, 1, 2].map(i => line(i, i * 10_000, i * 10_000 + 5000, 'Sara')), line(9, 50_000, 55_000), line(10, 150_000, 155_000)]
    expect(nameVoices(ls, t, 2)).toEqual([{ id: 9, speaker: 'Sara' }, { id: 10, speaker: 'Speaker 1' }])
  })
  describe('a name carried over to the rest of its voice', () => {
    const t = [turn(0, 100_000, 0), turn(100_000, 200_000, 1)]
    /** voice 0: lines with these names, then two with none (ids 90, 91); voice 1: one line with none (id 99) */
    const meeting = (names: string[]) => [
      ...names.map((n, i) => line(i, i * 1000, i * 1000 + 900, n)),
      line(90, 50_000, 55_000), line(91, 60_000, 65_000), line(99, 150_000, 155_000),
    ]
    const carried = (names: string[]) => nameVoices(meeting(names), t, 2).find(n => n.id === 90)?.speaker
    it('needs at least three lines with the name', () => {
      expect(carried(['Sara', 'Sara'])).toBe('Speaker 1')
      expect(carried(['Sara', 'Sara', 'Sara'])).toBe('Sara')
    })
    it('not when another name has a real share of the voice: two people may have been put together', () => {
      // three of four is most of them, but one in four being Ahmed is too many to call the voice Sara
      expect(carried(['Sara', 'Sara', 'Sara', 'Ahmed'])).toBe('Speaker 1')
      expect(carried(['Sara', 'Sara', 'Sara', 'Sara', 'Ahmed'])).toBe('Speaker 1')
      expect(carried(['Sara', 'Sara', 'Sara', 'Sara', 'Sara', 'Sara', 'Ahmed', 'Ahmed'])).toBe('Speaker 1')
    })
    it('a stray line with another name in a long run of one name does not stop it', () => {
      expect(carried([...new Array<string>(9).fill('Sara'), 'Ahmed'])).toBe('Sara')
    })
    it('not when no name has most of the lines', () => {
      expect(carried(['Sara', 'Sara', 'Sara', 'Ahmed', 'Ahmed', 'Ahmed'])).toBe('Speaker 1')
    })
    it('the lines that had a name keep it, whatever their voice got', () => {
      const ls = meeting(['Sara', 'Sara', 'Sara', 'Ahmed'])
      const named = nameVoices(ls, t, 2)
      expect(named.map(n => n.id).sort((a, b) => a - b)).toEqual([90, 91, 99])
    })
    it("a fix the person made is never changed, and counts like the call app's names", () => {
      // ids 0-2 fixed by hand to Dana: only the lines with no name follow
      const named = nameVoices(meeting(['Dana', 'Dana', 'Dana']), t, 2)
      expect(named).toEqual([{ id: 90, speaker: 'Dana' }, { id: 91, speaker: 'Dana' }, { id: 99, speaker: 'Speaker 1' }])
    })
    it('a voice label from an earlier pass carries over like a name (a meeting recorded on)', () => {
      expect(carried(['Speaker 2', 'Speaker 2', 'Speaker 2'])).toBe('Speaker 2')
    })
  })
  it('numbers new voices after the labels already used (a resumed meeting)', () => {
    const named = nameVoices([{ ...lines[2], speaker: 'Speaker 4' }, lines[4]], turns, 3)
    expect(named).toEqual([{ id: 5, speaker: 'Speaker 5' }])
  })
  it('leaves a lone voice with nothing named as Them', () => {
    expect(nameVoices([line(1, 0, 4000), line(2, 5000, 9000)], [turn(0, 10_000, 0)], 1)).toEqual([])
  })
})

describe('voiceTurns', () => {
  it('reads the audio in pieces, embeds each line in windows, and gives each line a voice', async () => {
    // two "voices": a line a second; the embedding says which half of the minute the window is in
    const engine: Engine = { embed: samples => Float32Array.from(samples[0] > 0 ? [1, 0.02, 0] : [0, 0.02, 1]) }
    const spans = Array.from({ length: 60 }, (_, i) => ({ startMs: i * 1000, endMs: i * 1000 + 900 }))
    async function* audio() {
      const a = new Float32Array(30 * RATE).fill(0.5), b = new Float32Array(30 * RATE).fill(-0.5)
      yield a.subarray(0, 7 * RATE); yield a.subarray(7 * RATE); yield b
    }
    const r = await voiceTurns(audio(), spans, engine)
    expect(r.voices).toBe(2)
    expect(r.turns).toHaveLength(60)
    expect(new Set(r.turns.slice(0, 30).map(t => t.voice)).size).toBe(1)
    expect(r.turns[0].voice).not.toBe(r.turns[59].voice)
  })
  it('gives no voice to a line too short to hear one in', async () => {
    const engine: Engine = { embed: () => Float32Array.from([1, 0, 0]) }
    async function* audio() { yield new Float32Array(5 * RATE).fill(0.1) }
    const r = await voiceTurns(audio(), [{ startMs: 0, endMs: 300 }], engine)
    expect(r).toEqual({ turns: [], voices: 0 })
  })
})

describe('a voice needs enough speech to be someone', () => {
  const span = (voice: number, ms: number, emb: number[]) => ({ voice, ms, emb })
  it('two lines are never five speakers: with no voice that has enough, everything is one voice', () => {
    expect(foldSmall([span(0, 6000, [1, 0]), span(3, 5000, [0, 1])])).toEqual({ voices: [0, 0], count: 1 })
    expect(foldSmall([])).toEqual({ voices: [], count: 0 })
  })
  it('a voice with a few seconds, or a single line, goes to the nearest voice that has enough', () => {
    const r = foldSmall([
      span(0, 6000, [1, 0]), span(0, 6000, [1, 0.1]), span(1, 5000, [0, 1]), span(1, 5000, [0.1, 1]),
      span(2, 3000, [0.9, 0.3]), span(3, 20_000, [0.2, 1]),
    ])
    // voice 2 (3 s) is nearest voice 0; voice 3 is long but one line, nearest voice 1
    expect(r.count).toBe(2)
    expect(r.voices).toEqual([0, 0, 1, 1, 0, 1])
  })
  it('voices that have enough are kept, the one heard most first', () => {
    const r = foldSmall([span(5, 4000, [1, 0]), span(5, 4000, [1, 0]), span(7, 9000, [0, 1]), span(7, 9000, [0, 1])])
    expect(r).toEqual({ voices: [1, 1, 0, 0], count: 2 })
    expect(VOICE_MIN_MS).toBe(8000)
  })
  it('the pass after a meeting uses it: a two-line recording stays one voice', async () => {
    // an embedding that differs from window to window, as little audio in a room does
    let n = 0
    const engine: Engine = { embed: () => { n++; return Float32Array.from([Math.cos(n * 1.3), Math.sin(n * 1.3), Math.cos(n * 0.7)]) } }
    async function* audio() { yield new Float32Array(14 * RATE).fill(0.1) }
    const r = await voiceTurns(audio(), [{ startMs: 0, endMs: 6000 }, { startMs: 7000, endMs: 13_000 }], engine)
    expect(r.voices).toBe(1)
    expect(r.turns.map(t => t.voice)).toEqual([0, 0])
  })
})

describe('a room: lines joined into voices by how alike they are', () => {
  /** a made-up voice by direction (degrees), with a wobble so no two lines are the same */
  const at = (deg: number, wobble = 0, ms = 4000) => ({ ms, emb: [Math.cos((deg + wobble) * Math.PI / 180), Math.sin((deg + wobble) * Math.PI / 180), 0.05] })
  const meeting = (lines: number) => Array.from({ length: lines }, (_, i) => at(i % 3 === 0 ? 85 : 0, (i % 5) * 4 - 8))
  it('finds two voices and who is who, the one heard most first', () => {
    const r = linkVoices(meeting(30))
    expect(r.count).toBe(2)
    expect(r.voices).toEqual(Array.from({ length: 30 }, (_, i) => (i % 3 === 0 ? 1 : 0)))
  })
  it('the same voices whatever the length of the meeting', () => {
    for (const n of [9, 15, 40, 120]) expect(linkVoices(meeting(n)).count).toBe(2)
  })
  it('one person talking is one voice, however their voice wanders', () => {
    expect(linkVoices(Array.from({ length: 40 }, (_, i) => at(0, (i % 9) * 5 - 20))).count).toBe(1)
  })
  it('a few seconds of something else never becomes a speaker', () => {
    const r = linkVoices([...meeting(30), at(170, 0, 3000), { ms: 5000, emb: [0, 0, 1] }])
    expect(r.count).toBe(2)
  })
  it('a line with two people in it takes the side it is nearer, and starts nothing', () => {
    const r = linkVoices([...meeting(30), at(40, 0, 9000)])
    expect(r.count).toBe(2)
    expect(r.voices[30]).toBe(0)
  })
  it('short lines take the nearest voice; with nothing long enough to go by everything is one voice', () => {
    const r = linkVoices([...meeting(30), at(84, 0, 700), at(2, 0, 700)])
    expect(r.voices.slice(30)).toEqual([1, 0])
    expect(linkVoices([at(0, 0, 900), at(85, 0, 900), at(0, 0, 900)])).toEqual({ voices: [0, 0, 0], count: 1 })
    expect(linkVoices([])).toEqual({ voices: [], count: 0 })
  })
  it('voices that came out apart but sound alike are one', () => {
    const r = foldSmall([
      { voice: 0, ms: 9000, emb: [1, 0] }, { voice: 0, ms: 9000, emb: [1, 0.1] },
      { voice: 1, ms: 5000, emb: [0.9, 0.4] }, { voice: 1, ms: 5000, emb: [0.9, 0.45] },
      { voice: 2, ms: 6000, emb: [0, 1] }, { voice: 2, ms: 6000, emb: [0.1, 1] },
    ])
    expect(r).toEqual({ voices: [0, 0, 0, 0, 1, 1], count: 2 })
  })
  it('the pass after a meeting groups a room this way', async () => {
    // the first half of each minute one voice, the second another; a third "voice" for one short stretch only
    const engine: Engine = { embed: samples => Float32Array.from(samples[0] > 0.6 ? [0, 1, 0] : samples[0] > 0 ? [1, 0.05, 0] : [0, 0.05, 1]) }
    const spans = Array.from({ length: 20 }, (_, i) => ({ startMs: i * 3000, endMs: i * 3000 + 2500 }))
    async function* audio() {
      const x = new Float32Array(60 * RATE)
      for (let s = 0; s < 60; s++) x.fill(s >= 57 ? 0.9 : s < 30 ? 0.5 : -0.5, s * RATE, (s + 1) * RATE)
      yield x
    }
    const r = await voiceTurns(audio(), spans, engine, undefined, undefined, true)
    expect(r.voices).toBe(2)
    expect(new Set(r.turns.slice(0, 10).map(t => t.voice)).size).toBe(1)
    expect(r.turns[0].voice).not.toBe(r.turns[12].voice)
  })
})
