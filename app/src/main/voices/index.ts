import type { Store } from '../store'
import type { Queue } from '../notes/queue'
import type { VoicesProgress } from '../../shared/types'
import { inRoom, micBlank } from '../../shared/micVoice'
import { LABEL, nameVoices, unnamed } from './assign'
import type { VoicesEvent, VoicesRequest } from './worker'

/**
 * Who said what on the other side, told apart by voice once a meeting is over: never while it records. Runs after
 * the transcript is final and the call app's names are in, before the summary is written (the summary uses the names,
 * and a summarised meeting may have its audio removed). Only lines still marked Them get a name (assign.ts), so the
 * call app's names and the person's own fixes always stand. Nothing about a voice is kept: the embeddings live only
 * in the utility process, for the length of one meeting.
 *
 * A room heard on one microphone (nothing from a call, shared/micVoice.ts inRoom) is told apart on the mic's track
 * instead: with two or more voices every one of them gets a number, the person's own too (nobody is guessed to be
 * "You"); with one voice the lines stay as they are. On a call the mic is always the person.
 *
 * Each pass is a job in the model queue (notes/queue.ts), so it never runs next to the notes model's work, and on a
 * small Mac never while a meeting records.
 */

/**
 * The grouping in use. Raised when it changes, so meetings told apart by an older one are done again where their
 * recording is still on the computer (catchUp). 2: a room grouped line by line, and a voice needs enough speech.
 */
export const VOICES_VERSION = 2

/** The summary waits this long for the voices, so it is written with them; past it the summary goes first and the labels land after it */
export const VOICES_WAIT_MS = 2 * 60_000

type Told = { turns: Array<{ startMs: number; endMs: number; voice: number }>; voices: number }
/** One recording's voices told apart (process.ts runs the worker); rejects when stopped through the signal */
export type TellApart = (request: VoicesRequest, onProgress: (e: Extract<VoicesEvent, { type: 'progress' | 'grouping' }>) => void, signal: AbortSignal) => Promise<Told>

export function hookVoices(p: {
  store: Pick<Store, 'meeting' | 'segments' | 'setSegmentSpeakers' | 'speakerOrder'>
  queue: Pick<Queue, 'enqueue' | 'later'>
  /** telling speakers apart is on in Settings */
  on: () => boolean
  /** the voice model's file once it is downloaded and checked (model.ts) */
  model: () => string | undefined
  /** a side's recording (the other side's on a call, the mic's for a room), or null when there is none */
  trackFile: (id: string, track: 'me' | 'them') => string | null
  /** the meetings that had a pass, kept between starts, so each is told apart once without being asked (passed.ts) */
  passed?: { version(id: string): number | undefined; add(id: string, version: number): void }
  /** every finished meeting, newest first: the ones never told apart whose recording is still here are done by themselves */
  meetings?: () => string[]
  /** the recorder, which decodes its own files */
  helper: () => string
  tellApart: TellApart
  /** lines got their names: the window reads them again, and the summary may be due */
  changed: (id: string) => void
  /** how far it has got, for the note's progress bar; phase done when it is over (named or not) */
  progress?: (v: VoicesProgress) => void
  /** off: nothing runs (fake mode, unless a test asks for voices) */
  off?: boolean
  /** a test's stand-in for the model: no download, no worker; each line of the other side another voice, in turn,
   * with the same progress, naming and refresh as the real thing */
  fake?: boolean
  summaryWaitMs?: number
  log?: (msg: string) => void
}) {
  const log = p.log ?? ((s: string) => console.info(s))
  const runs = new Map<string, Promise<void>>()
  /** each meeting's latest progress, for a window opened partway through */
  const now = new Map<string, VoicesProgress>()
  const tell = (v: VoicesProgress) => {
    if (v.phase === 'done') now.delete(v.meetingId); else now.set(v.meetingId, v)
    p.progress?.(v)
  }
  const clamp = (x: number) => Math.max(0, Math.min(1, x))
  /** the side to tell apart: the mic's in a room, the other side's on a call; and which of its lines have no name yet */
  const sideOf = (id: string) => {
    const all = p.store.segments(id), room = inRoom(all), track: 'me' | 'them' = room ? 'me' : 'them'
    const blank = room ? micBlank : unnamed
    // told apart by an older grouping: the numbers that pass gave are given again. Only those: a name from the call
    // app or one the person set never reads "Speaker 3", so it stays (and still carries to the rest of its voice)
    const again = (p.passed?.version(id) ?? VOICES_VERSION) < VOICES_VERSION
    const open = again ? (speaker: string | null) => blank(speaker) || LABEL.test(speaker ?? '') : blank
    return { room, track, open, again, empty: room ? 'me' : null, lines: all.filter(s => s.track === track) }
  }
  /** a finished meeting with lines of the other side still to name */
  const due = (id: string) => {
    const m = p.store.meeting(id)
    if (!m || m.state === 'recording') return false
    const side = sideOf(id)
    return side.lines.some(s => side.open(s.speaker))
  }

  const pass = async (id: string, signal: AbortSignal) => {
    if (!p.on() || !due(id)) return
    const embedding = p.fake ? '' : p.model()
    if (embedding === undefined) { log('voices: the voice model is not on this computer yet'); return }
    const { room, track } = sideOf(id)
    const file = p.trackFile(id, track)
    if (!file) { log(`voices: no recording of ${room ? 'the microphone' : 'the other side'}`); return }
    const started = Date.now()
    tell({ meetingId: id, phase: 'listening', fraction: 0 })
    try {
      // every line of the other side, named or not: names already there carry over to the rest of their voice
      const spans = sideOf(id).lines.map(s => ({ startMs: s.startMs, endMs: s.endMs }))
      // the bar runs to the last line of the other side (the audio after it holds nothing to name)
      const total = Math.max(1, ...spans.map(s => s.endMs)) / 1000
      const onProgress = (e: Extract<VoicesEvent, { type: 'progress' | 'grouping' }>) =>
        tell(e.type === 'grouping' ? { meetingId: id, phase: 'grouping', fraction: 1 } : { meetingId: id, phase: 'listening', fraction: clamp(e.seconds / total) })
      const { turns, voices } = p.fake ? await fakeVoices(spans, total, onProgress) : await p.tellApart({ file, helper: p.helper(), embedding, spans, room }, onProgress, signal)
      // stopped for a recording: the queue runs it again from the start afterwards
      signal.throwIfAborted()
      // read again: the person may have named someone while this ran, and theirs stands
      const now = sideOf(id), lines = now.lines
      if (p.store.meeting(id)?.state === 'recording' || now.track !== track) return
      const given = nameVoices(lines, turns, voices, { open: now.open })
      // done again: a number from the older pass that no voice has now comes off, back to how the line was recorded
      const got = new Set(given.map(n => n.id))
      const off = now.again ? lines.filter(l => !got.has(l.id) && LABEL.test(l.speaker ?? '')).map(l => ({ id: l.id, speaker: now.empty })) : []
      const named = given.filter(n => lines.find(l => l.id === n.id)?.speaker !== n.speaker)
      if (named.length || off.length) {
        p.store.setSegmentSpeakers([...named, ...off])
        for (const name of new Set(named.map(n => n.speaker))) p.store.speakerOrder(id, name)
        p.changed(id)
      }
      // counts only: main.log is pasted into public issues
      p.passed?.add(id, VOICES_VERSION)
      log(`voices: ${voices} told apart in ${Math.round((Date.now() - started) / 1000)} s, ${given.length} of ${lines.length} lines of ${room ? 'the microphone (a room)' : 'the other side'} named${now.again ? ` (done again with the newer grouping: ${named.length} changed, ${off.length} numbers taken off)` : ''}`)
    } finally {
      // also when stopped: no bar while it waits for its next turn
      if (now.has(id)) tell({ meetingId: id, phase: 'done' })
    }
  }

  /** tells the voices of a finished meeting apart (once at a time); resolves when its lines have their names, or it gave up. Never rejects */
  const run = (id: string, low = false): Promise<void> => {
    if (p.off || !p.on()) return Promise.resolve()
    const pending = runs.get(id)
    if (pending) return pending
    const job = Promise.resolve().then(() => {
        if (!due(id)) return
        const queued = p.queue.enqueue(signal => pass(id, signal), 'voices', id)
        // low: behind everything else (a meeting from earlier, caught up on)
        if (low) p.queue.later(id, 'voices')
        return queued
      })
      .catch(e => console.error('voices: telling the voices apart failed', e))
      .finally(() => { runs.delete(id) })
    runs.set(id, job)
    return job
  }

  /**
   * Meetings recorded before this, or while the voice model was still downloading: each one whose recording is still
   * on the computer is told apart once, by itself, behind everything else in the queue.
   */
  const catchUp = () => {
    if (p.off || !p.on() || !p.passed || !p.meetings || (!p.fake && p.model() === undefined)) return
    for (const id of p.meetings()) {
      if ((p.passed.version(id) ?? 0) >= VOICES_VERSION || runs.has(id)) continue
      const m = p.store.meeting(id)
      if (!m || m.state === 'recording' || !due(id) || !p.trackFile(id, sideOf(id).track)) continue
      log(p.passed.version(id) === undefined ? 'voices: a meeting recorded earlier is told apart now' : 'voices: a meeting told apart by an older grouping is done again')
      void run(id, true)
    }
  }

  return {
    run,
    catchUp,
    /**
     * For the summary: the same pass, waited on for at most VOICES_WAIT_MS. Past that it resolves anyway, and the pass
     * goes behind the summary in the queue: its labels land afterwards.
     */
    async forSummary(id: string): Promise<void> {
      const job = run(id)
      let timer: NodeJS.Timeout | undefined
      const late = await Promise.race([job.then(() => false), new Promise<boolean>(r => { timer = setTimeout(() => r(true), p.summaryWaitMs ?? VOICES_WAIT_MS) })])
      clearTimeout(timer)
      if (late) { log('voices: the summary goes first, the voices are told apart after it'); p.queue.later(id, 'voices') }
    },
    /** resolves once no pass is waiting or running for the meeting: its recording is needed until then */
    settled: (id: string): Promise<void> => runs.get(id) ?? Promise.resolve(),
    /** how far a meeting's voices have got, or null when nothing is running for it */
    progress: (id: string): VoicesProgress | null => now.get(id) ?? null,
  }
}
export type Voices = ReturnType<typeof hookVoices>

/** tests: the voices "heard" in a few steps, each line another voice in turn (two voices) */
async function fakeVoices(spans: Array<{ startMs: number; endMs: number }>, total: number, onProgress: (e: Extract<VoicesEvent, { type: 'progress' | 'grouping' }>) => void) {
  for (let i = 1; i <= 4; i++) { await new Promise(r => setTimeout(r, 400)); onProgress({ type: 'progress', seconds: (total * i) / 4 }) }
  onProgress({ type: 'grouping' })
  await new Promise(r => setTimeout(r, 300))
  return { turns: spans.map((s, i) => ({ ...s, voice: i % 2 })), voices: 2 }
}
