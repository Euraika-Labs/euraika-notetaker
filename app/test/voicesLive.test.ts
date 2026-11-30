import { afterEach, describe, expect, it } from 'vitest'
import { mkdtempSync, rmSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { openStore, type Store } from '../src/main/store'
import { LineVoices } from '../src/main/voices/liveLines'
import { afterCall, fixedBy, KEEP_S, LIVE_BACKLOG_MS, liveLabels, newClips, RecentAudio, skipReason, stableNumbers, type LiveLine } from '../src/main/voices/live'
import { hookLiveVoices, type LiveWorker } from '../src/main/voices/liveHook'
import { hookVoices } from '../src/main/voices'
import { createQueue } from '../src/main/notes/queue'
import { liveSpeakerLabelsOn } from '../src/main/settings'
import { RATE, type Engine } from '../src/main/voices/run'

const dirs: string[] = []
const stores: Store[] = []
afterEach(() => {
  stores.splice(0).forEach((s) => s.close())
  dirs.splice(0).forEach((d) => rmSync(d, { recursive: true, force: true }))
})

const line = (id: number, startMs: number, endMs: number, speaker: string | null = null): LiveLine => ({ id, startMs, endMs, speaker })
/** a made-up voice: every sample of its audio has one value, and the embedding says which */
const tone = (seconds: number, value: number) => new Float32Array(Math.round(seconds * RATE)).fill(value)
const engine = (calls = { n: 0 }): Engine => ({ embed: (samples) => { calls.n++; return Float32Array.from(samples[0] > 0 ? [1, 0.02, 0] : [0, 0.02, 1]) } })

describe('the setting', () => {
  it('is on in this test build unless turned off, and needs telling speakers apart itself', () => {
    expect(liveSpeakerLabelsOn({})).toBe(true)
    expect(liveSpeakerLabelsOn({ liveSpeakerLabels: false })).toBe(false)
    expect(liveSpeakerLabelsOn({ liveSpeakerLabels: true, tellSpeakersApart: false })).toBe(false)
  })
})

describe("the other side's recent audio", () => {
  it('gives back a stretch on meeting time, and nothing once it is too old or not here yet', () => {
    const a = new RecentAudio(10)
    for (let s = 0; s < 25; s++) a.push(s * 1000, tone(1, s))
    expect(a.slice(20_000, 21_000)?.[0]).toBe(20)
    expect(a.slice(24_000, 25_000)?.length).toBe(RATE)
    expect(a.slice(3000, 4000)).toBeNull()
    expect(a.slice(24_500, 26_000)).toBeNull()
  })
  it('keeps every sample on its time across a small gap, and starts over after a jump (a pause)', () => {
    const a = new RecentAudio(30)
    a.push(0, tone(1, 1))
    a.push(1200, tone(1, 2))
    expect(a.slice(1200, 2200)?.every((x) => x === 2)).toBe(true)
    expect(a.slice(1000, 1200)?.every((x) => x === 0)).toBe(true)
    a.push(60_000, tone(1, 3))
    expect(a.slice(0, 1000)).toBeNull()
    expect(a.slice(60_000, 61_000)?.[0]).toBe(3)
  })
  it('holds three minutes', () => { expect(KEEP_S).toBe(180) })
})

describe('which lines a pass listens to', () => {
  const audio = new RecentAudio(60)
  audio.push(0, tone(30, 1))
  it('only new ones, long enough to judge, whose audio is still here', () => {
    const lines = [line(1, 0, 4000), line(2, 5000, 5800), line(3, 6000, 9000), line(4, 28_000, 33_000)]
    expect(newClips(lines, new Set([1]), audio).map((c) => c.id)).toEqual([3])
  })
})

describe('one embedding a line, never worked out twice', () => {
  it('a line heard before costs nothing the next pass', () => {
    const calls = { n: 0 }, e = engine(calls), heard = new LineVoices()
    expect(heard.add([{ id: 1, samples: tone(2, 0.5) }, { id: 2, samples: tone(2, -0.5) }], e)).toBe(2)
    const after = calls.n
    expect(heard.add([{ id: 1, samples: tone(2, 0.5) }, { id: 3, samples: tone(2, 0.5) }], e)).toBe(1)
    // only the new line's windows were listened to
    expect(calls.n - after).toBe(after / 2)
    expect(heard.size).toBe(3)
  })
  it('a long line is sampled, not listened to from end to end', () => {
    const calls = { n: 0 }
    new LineVoices().add([{ id: 1, samples: tone(60, 0.5) }], engine(calls))
    expect(calls.n).toBeLessThanOrEqual(6)
  })
  it('groups every line heard so far into voices', () => {
    const heard = new LineVoices(), e = engine()
    heard.add(Array.from({ length: 12 }, (_, i) => ({ id: i, samples: tone(2, i % 2 ? 0.5 : -0.5) })), e)
    const g = heard.group()
    expect(g.voices).toBe(2)
    const of = new Map(g.lines)
    expect(of.get(0)).toBe(of.get(2))
    expect(of.get(0)).not.toBe(of.get(1))
  })
})

describe('when a pass is skipped', () => {
  it('while the one before is still running', () => {
    expect(skipReason({ running: true, backlogMs: 0, clips: 3 })).toMatch(/still running/)
  })
  it('while transcription is behind', () => {
    expect(skipReason({ running: false, backlogMs: LIVE_BACKLOG_MS + 1, clips: 3 })).toMatch(/behind/)
    expect(skipReason({ running: false, backlogMs: LIVE_BACKLOG_MS, clips: 3 })).toBeNull()
  })
  it('when there is nothing new to listen to', () => {
    expect(skipReason({ running: false, backlogMs: 0, clips: 0 })).toMatch(/no new lines/)
  })
})

describe('numbers that stay put', () => {
  const startOf = (id: number) => id * 1000
  it('whoever is heard first is Speaker 1', () => {
    const numbers = new Map<number, number>()
    // the grouping calls the later voice 0: the numbers go by who spoke first all the same
    const r = stableNumbers([[1, 1], [2, 0], [3, 1]], numbers, startOf, 1)
    expect([...r.numberOf]).toEqual(expect.arrayContaining([[1, 1], [0, 2]]))
    expect(r.next).toBe(3)
    expect([...numbers]).toEqual([[1, 1], [2, 2], [3, 1]])
  })
  it('a voice keeps its number when the next pass numbers the groups differently', () => {
    const numbers = new Map<number, number>()
    let next = stableNumbers([[1, 0], [2, 1], [3, 0]], numbers, startOf, 1).next
    // the same people, group indexes swapped, and a third voice joins
    const r = stableNumbers([[1, 1], [2, 0], [3, 1], [4, 0], [5, 2]], numbers, startOf, next)
    next = r.next
    expect(numbers.get(1)).toBe(1); expect(numbers.get(3)).toBe(1)
    expect(numbers.get(2)).toBe(2); expect(numbers.get(4)).toBe(2)
    expect(numbers.get(5)).toBe(3)
    expect(next).toBe(4)
  })
  it('one voice that splits in two: the bigger part keeps the number, the other takes a new one', () => {
    const numbers = new Map<number, number>([[1, 1], [2, 1], [3, 1], [4, 1]])
    const r = stableNumbers([[1, 0], [2, 0], [3, 0], [4, 1]], numbers, startOf, 2)
    expect(numbers.get(1)).toBe(1); expect(numbers.get(4)).toBe(2)
    expect(r.next).toBe(3)
  })
  it('two voices that turn out to be one take the number most of their lines had; the other number is not used again', () => {
    const numbers = new Map<number, number>([[1, 1], [2, 1], [3, 2]])
    const r = stableNumbers([[1, 0], [2, 0], [3, 0], [4, 1]], numbers, startOf, 3)
    expect(numbers.get(3)).toBe(1)
    expect(numbers.get(4)).toBe(3)
    expect(r.next).toBe(4)
  })
})

describe('the labels a pass writes', () => {
  const grouped: Array<[number, number]> = [[1, 0], [2, 1], [3, 0], [4, 1]]
  const numberOf = new Map([[0, 1], [1, 2]])
  it('Speaker 1, 2 on the lines with no name', () => {
    const lines = [line(1, 0, 2000), line(2, 3000, 5000), line(3, 6000, 8000), line(4, 9000, 11_000)]
    expect(liveLabels(lines, grouped, 2, numberOf, new Map())).toEqual([
      { id: 1, speaker: 'Speaker 1' }, { id: 2, speaker: 'Speaker 2' }, { id: 3, speaker: 'Speaker 1' }, { id: 4, speaker: 'Speaker 2' },
    ])
  })
  it("never a line the call app named or the person fixed, even when its voice has another number", () => {
    const lines = [line(1, 0, 2000, 'Priya Nair'), line(2, 3000, 5000, 'Dana Lund'), line(3, 6000, 8000), line(4, 9000, 11_000)]
    expect(liveLabels(lines, grouped, 2, numberOf, new Map()).map((l) => l.id)).toEqual([3, 4])
  })
  it('a label an earlier pass gave may change; one the person typed that looks the same may not', () => {
    const lines = [line(1, 0, 2000, 'Speaker 2'), line(2, 3000, 5000, 'Speaker 2'), line(3, 6000, 8000, 'Speaker 2'), line(4, 9000, 11_000, 'Speaker 2')]
    // line 1 was labelled by a pass (provisional), line 3 was set by hand
    const out = liveLabels(lines, grouped, 2, numberOf, new Map([[1, 'Speaker 2']]))
    expect(out).toEqual([{ id: 1, speaker: 'Speaker 1' }])
  })
  it('nothing is written again when nothing changed', () => {
    const lines = [line(1, 0, 2000, 'Speaker 1'), line(2, 3000, 5000, 'Speaker 2')]
    expect(liveLabels(lines, [[1, 0], [2, 1]], 2, numberOf, new Map([[1, 'Speaker 1'], [2, 'Speaker 2']]))).toEqual([])
  })
  it('one voice and nobody named: nothing to tell apart yet', () => {
    expect(liveLabels([line(1, 0, 2000), line(2, 3000, 5000)], [[1, 0], [2, 0]], 1, new Map([[0, 1]]), new Map())).toEqual([])
  })
  it('a line too short to be listened to stays as it is', () => {
    expect(liveLabels([line(1, 0, 2000), line(2, 3000, 5000), line(9, 5100, 5600)], [[1, 0], [2, 1]], 2, numberOf, new Map()).map((l) => l.id)).toEqual([1, 2])
  })
  it("a voice the person named three times gives the rest of its lines that name", () => {
    const g: Array<[number, number]> = [[1, 0], [2, 0], [3, 0], [4, 0], [5, 1]]
    const lines = [line(1, 0, 2000, 'Dana Lund'), line(2, 3000, 5000, 'Dana Lund'), line(3, 6000, 8000, 'Dana Lund'), line(4, 9000, 11_000), line(5, 12_000, 14_000)]
    expect(liveLabels(lines, g, 2, numberOf, new Map())).toEqual([{ id: 4, speaker: 'Dana Lund' }, { id: 5, speaker: 'Speaker 2' }])
  })
})

describe('when the meeting stops', () => {
  it('labels a pass gave are taken off for the pass after the meeting; names the person set stay, and come back if something wrote over them', () => {
    const provisional = new Map([[1, 'Speaker 1'], [2, 'Speaker 2'], [4, 'Speaker 1']])
    const fixed = new Map([[3, 'Dana Lund'], [5, 'Speaker 2']])
    const lines = [
      line(1, 0, 2000, 'Speaker 1'),      // still the live label: off
      line(2, 3000, 5000, 'Priya Nair'),  // the call app named it since: stays
      line(3, 6000, 8000, null),          // theirs, wiped by the call app's last look: back
      line(4, 9000, 11_000, null),        // already off
      line(5, 12_000, 14_000, 'Speaker 2'), // theirs, even though it reads like a label: stays
      line(6, 15_000, 17_000, 'Speaker 3'), // from an earlier recording of this meeting: not ours to touch
    ]
    expect(afterCall(lines, provisional, fixed)).toEqual([{ id: 1, speaker: null }, { id: 3, speaker: 'Dana Lund' }])
  })
  it('knows which lines the person just changed', () => {
    const before = [line(1, 0, 1, 'Speaker 1'), line(2, 2, 3, 'Speaker 1'), line(3, 4, 5, 'Speaker 2'), line(4, 6, 7, null)]
    const after = [line(1, 0, 1, 'Dana Lund'), line(2, 2, 3, 'Dana Lund'), line(3, 4, 5, 'Speaker 2'), line(4, 6, 7, null)]
    expect(fixedBy(before, after)).toEqual([[1, 'Dana Lund'], [2, 'Dana Lund']])
  })
})

describe('a call with live labels on, start to finish', () => {
  function setup(o: { on?: () => boolean; model?: () => string | undefined; backlogMs?: () => number; deferred?: boolean; room?: boolean } = {}) {
    const d = mkdtempSync(join(tmpdir(), 'yogurt-live-')); dirs.push(d)
    const store = openStore(join(d, 'yogurt.db')); stores.push(store)
    const m = store.createMeeting({ title: 'Sync', startedAt: 1, endedAt: null, eventId: null, app: null, attendees: [], state: 'recording' })
    const starts: Array<(m: { id: string; transcriptionDeferred?: boolean }) => void> = [], stops: Array<(m: { id: string }) => void> = []
    let feed: (track: 'me' | 'them', ms: number, samples: Float32Array) => void = () => {}
    // a room: everyone is heard on the microphone, and its lines are saved as the person's own
    let track: 'me' | 'them' = o.room ? 'me' : 'them'
    const logs: string[] = [], changed: string[] = []
    const heard = new LineVoices(), e = engine()
    const worker = { started: 0, stopped: 0, passes: 0, hold: undefined as Promise<void> | undefined }
    let settle!: () => void
    const settled = new Promise<void>((r) => { settle = r })
    const start = (): LiveWorker => {
      worker.started++
      return {
        pass: async (request) => { worker.passes++; await worker.hold; const embedded = heard.add(request.clips, e); return { type: 'pass', embedded, cached: heard.size, ...heard.group() } },
        stop: () => { worker.stopped++ },
      }
    }
    const live = hookLiveVoices({
      store, on: o.on ?? (() => true), model: o.model ?? (() => '/models/voices/voice.onnx'), backlogMs: o.backlogMs ?? (() => 0),
      onStart: (fn) => starts.push(fn), onStop: (fn) => stops.push(fn), onAudio: (fn) => fn(m.id, (cb) => { feed = cb }),
      start, settled: () => settled, changed: (id) => changed.push(id), passMs: 3_600_000, log: (s) => logs.push(s),
    })
    let at = 0
    /** the other side says a line: its audio comes in, then its saved line */
    const say = (voice: number, seconds = 2, speaker: string | null = null) => {
      feed(track, at, tone(seconds, voice)); feed(track, at + seconds * 1000, tone(0.5, 0.001))
      store.addSegments([{ meetingId: m.id, track, startMs: at, endMs: at + seconds * 1000, text: 'Made-up words.', speaker: track === 'me' ? speaker ?? 'me' : speaker }])
      at += seconds * 1000 + 500
    }
    const them = () => store.segments(m.id).filter((s) => s.track === 'them')
    const mic = () => store.segments(m.id).filter((s) => s.track === 'me')
    return { store, m, live, logs, changed, worker, say, them, mic, settle, call: () => { track = 'them' },
      begin: () => starts.forEach((f) => f({ id: m.id, transcriptionDeferred: o.deferred })),
      end: () => { store.updateMeeting(m.id, { state: 'stopped' }); stops.forEach((f) => f({ id: m.id })) } }
  }

  it('labels the other side as the call goes on, the first voice heard as Speaker 1, and logs each pass', async () => {
    const s = setup()
    s.begin()
    for (let i = 0; i < 6; i++) s.say(i % 2 ? 0.5 : -0.5)
    await s.live.passNow(s.m.id)
    expect(s.them().map((l) => l.speaker)).toEqual(['Speaker 1', 'Speaker 2', 'Speaker 1', 'Speaker 2', 'Speaker 1', 'Speaker 2'])
    expect(s.changed).toEqual([s.m.id])
    expect(s.logs.at(-1)).toMatch(/^pass \(call, other side\): 6 lines embedded \(6 so far\), 2 voices found, 6 labels changed, \d+ ms$/)
    // the next pass listens only to what is new, and the numbers stay
    s.say(0.5); s.say(-0.5); s.say(0.5, 0.8)
    await s.live.passNow(s.m.id)
    expect(s.logs.at(-1)).toMatch(/^pass \(call, other side\): 2 lines embedded \(8 so far\), 2 voices found, 2 labels changed/)
    expect(s.them().map((l) => l.speaker)).toEqual(['Speaker 1', 'Speaker 2', 'Speaker 1', 'Speaker 2', 'Speaker 1', 'Speaker 2', 'Speaker 2', 'Speaker 1', null])
  })
  it("the voice model's process starts with the first pass that has lines, and goes when the meeting stops", async () => {
    const s = setup()
    s.begin()
    await s.live.passNow(s.m.id)
    expect(s.worker.started).toBe(0)
    s.say(0.5); s.say(-0.5)
    await s.live.passNow(s.m.id)
    expect(s.worker.started).toBe(1)
    s.end()
    expect(s.worker.stopped).toBe(1)
    expect(s.live.active(s.m.id)).toBe(false)
  })
  it('skips a pass while the one before runs or transcription is behind, and says so', async () => {
    let backlog = 30_000
    const s = setup({ backlogMs: () => backlog })
    s.begin()
    s.say(0.5); s.say(-0.5)
    await s.live.passNow(s.m.id)
    expect(s.worker.passes).toBe(0)
    expect(s.logs.at(-1)).toBe('skipped: transcription is 30 s behind')
    backlog = 0
    let release!: () => void
    s.worker.hold = new Promise<void>((r) => { release = r })
    const first = s.live.passNow(s.m.id)
    s.say(0.5)
    await s.live.passNow(s.m.id)
    expect(s.logs.at(-1)).toBe('skipped: the pass before is still running')
    release(); await first
    expect(s.worker.passes).toBe(1)
  })
  it('does nothing when it is off, when the meeting is transcribed after the call, or before the voice model is here', async () => {
    for (const o of [{ on: () => false }, { deferred: true }, { model: () => undefined }]) {
      const s = setup(o)
      s.begin()
      s.say(0.5); s.say(-0.5)
      await s.live.passNow(s.m.id)
      expect(s.live.active(s.m.id)).toBe(false)
      expect(s.worker.started).toBe(0)
      expect(s.them().map((l) => l.speaker)).toEqual([null, null])
    }
  })
  it('a name from the call app or the person always wins, and a rename made during the call survives the pass after it', async () => {
    const s = setup()
    s.begin()
    s.say(0.5, 2, 'Priya Nair')
    for (let i = 0; i < 5; i++) s.say(i % 2 ? 0.5 : -0.5)
    await s.live.passNow(s.m.id)
    // Priya's voice was heard first, so it is number 1 on the lines of hers the call app did not name
    expect(s.them().map((l) => l.speaker)).toEqual(['Priya Nair', 'Speaker 2', 'Speaker 1', 'Speaker 2', 'Speaker 1', 'Speaker 2'])
    // the person renames every line of Speaker 2 during the call
    expect(s.live.fixing(s.m.id, () => s.store.setSpeaker(s.m.id, { from: 'Speaker 2' }, 'Dana Lund'))).toBe(3)
    s.say(-0.5); s.say(0.5)
    await s.live.passNow(s.m.id)
    // their name stands, and with three lines it carries to that voice's new line
    expect(s.them().map((l) => l.speaker)).toEqual(['Priya Nair', 'Dana Lund', 'Speaker 1', 'Dana Lund', 'Speaker 1', 'Dana Lund', 'Dana Lund', 'Speaker 1'])

    // the meeting stops; the call app's last look wipes what it has no name for, as it does today
    s.end()
    const queue = createQueue({ recording: () => false, smallMac: false })
    const voices = hookVoices({
      store: s.store, queue, on: () => true, model: () => '/models/voices/voice.onnx', trackFile: () => '/meetings/them.ogg', helper: () => '/bin/yogurt-audio',
      before: (id) => s.live.finished(id), changed: () => {},
      // the pass after the meeting hears the whole recording and has its own numbering (the voice heard most first)
      tellApart: async (r) => ({ turns: r.spans.map((x, i) => ({ ...x, voice: [1, 0, 1, 0, 1, 0, 0, 1][i] })), voices: 2 }),
    })
    const after = voices.run(s.m.id)
    s.store.setSegmentSpeakers(s.them().filter((l) => l.speaker !== 'Priya Nair').map((l) => ({ id: l.id, speaker: null })))
    s.settle()
    await after
    const names = s.them().map((l) => l.speaker)
    // theirs are back, the live labels are gone, and the pass after the meeting named the rest from the names that stand
    expect(names).toEqual(['Priya Nair', 'Dana Lund', 'Speaker 1', 'Dana Lund', 'Speaker 1', 'Dana Lund', 'Dana Lund', 'Speaker 1'])
    expect(s.logs.at(-1)).toMatch(/^meeting over: \d+ provisional labels, \d+ taken off for the pass after the meeting, 3 names set by hand kept$/)
  })
  it('a room on one microphone: the mic\'s lines get the numbers, every voice one, and nobody is guessed to be You', async () => {
    const s = setup({ room: true })
    s.begin()
    for (let i = 0; i < 6; i++) s.say(i % 2 ? 0.5 : -0.5)
    await s.live.passNow(s.m.id)
    expect(s.mic().map((l) => l.speaker)).toEqual(['Speaker 1', 'Speaker 2', 'Speaker 1', 'Speaker 2', 'Speaker 1', 'Speaker 2'])
    expect(s.logs.at(-1)).toMatch(/^pass \(room, microphone\): 6 lines embedded \(6 so far\), 2 voices found, 6 labels changed, \d+ ms$/)
    // one voice so far in another room: nothing to tell apart, the lines stay as recorded
    const one = setup({ room: true })
    one.begin()
    for (let i = 0; i < 4; i++) one.say(0.5)
    await one.live.passNow(one.m.id)
    expect(one.mic().every((l) => l.speaker === 'me')).toBe(true)
    // when the meeting stops the labels come off again (back to as recorded) for the pass after it
    s.end(); s.settle()
    await s.live.finished(s.m.id)
    expect(s.mic().every((l) => l.speaker === 'me')).toBe(true)
  })
  it('a room that turns into a call: the mic is the person again, and the other side is told apart', async () => {
    const s = setup({ room: true })
    s.begin()
    for (let i = 0; i < 4; i++) s.say(i % 2 ? 0.5 : -0.5)
    await s.live.passNow(s.m.id)
    expect(s.mic().map((l) => l.speaker)).toEqual(['Speaker 1', 'Speaker 2', 'Speaker 1', 'Speaker 2'])
    s.call()
    for (let i = 0; i < 6; i++) s.say(i % 2 ? 0.5 : -0.5)
    await s.live.passNow(s.m.id)
    expect(s.mic().every((l) => l.speaker === 'me')).toBe(true)
    expect(s.them().map((l) => l.speaker)).toEqual(['Speaker 1', 'Speaker 2', 'Speaker 1', 'Speaker 2', 'Speaker 1', 'Speaker 2'])
    expect(s.logs.some((l) => /^now a call: the other side is told apart \(4 labels taken off\)$/.test(l))).toBe(true)
  })
  it('a pass that fails changes nothing, and after three the rest of the meeting is left alone', async () => {
    const s = setup()
    s.begin()
    s.worker.hold = Promise.reject(new Error('the live voices process ended (1)'))
    s.worker.hold.catch(() => {})
    for (let i = 0; i < 3; i++) { s.say(0.5); await s.live.passNow(s.m.id) }
    expect(s.them().every((l) => l.speaker === null)).toBe(true)
    expect(s.logs.at(-1)).toBe('stopped for this meeting after 3 failed passes')
    expect(s.worker.stopped).toBe(3)
  })
})
