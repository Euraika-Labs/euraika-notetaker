import type { Store } from '../store'
import type { Queue } from '../notes/queue'
import type { VoicesProgress } from '../../shared/types'
import { nameVoices, unnamed } from './assign'
import type { VoicesEvent, VoicesRequest } from './worker'

/**
 * Who said what on the other side, told apart by voice once a meeting is over: never while it records. Runs after
 * the transcript is final and the call app's names are in, before the summary is written (the summary uses the names,
 * and a summarised meeting may have its audio removed). Only lines still marked Them get a name (assign.ts), so the
 * call app's names and the person's own fixes always stand. Nothing about a voice is kept: the embeddings live only
 * in the utility process, for the length of one meeting.
 *
 * Each pass is a job in the model queue (notes/queue.ts), so it never runs next to the notes model's work, and on a
 * small Mac never while a meeting records.
 */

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
  /** the other side's recording, or null when there is none */
  trackFile: (id: string) => string | null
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
  /** something to wait for before a meeting is looked at (the live labels given during the call are taken off first, liveHook.ts) */
  before?: (id: string) => Promise<void>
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
  const them = (id: string) => p.store.segments(id).filter(s => s.track === 'them')
  /** a finished meeting with lines of the other side still to name */
  const due = (id: string) => {
    const m = p.store.meeting(id)
    return !!m && m.state !== 'recording' && them(id).some(s => unnamed(s.speaker))
  }

  const pass = async (id: string, signal: AbortSignal) => {
    if (!p.on() || !due(id)) return
    const embedding = p.fake ? '' : p.model()
    if (embedding === undefined) { log('voices: the voice model is not on this computer yet'); return }
    const file = p.trackFile(id)
    if (!file) { log('voices: no recording of the other side'); return }
    const started = Date.now()
    tell({ meetingId: id, phase: 'listening', fraction: 0 })
    try {
      // every line of the other side, named or not: names already there carry over to the rest of their voice
      const spans = them(id).map(s => ({ startMs: s.startMs, endMs: s.endMs }))
      // the bar runs to the last line of the other side (the audio after it holds nothing to name)
      const total = Math.max(1, ...spans.map(s => s.endMs)) / 1000
      const onProgress = (e: Extract<VoicesEvent, { type: 'progress' | 'grouping' }>) =>
        tell(e.type === 'grouping' ? { meetingId: id, phase: 'grouping', fraction: 1 } : { meetingId: id, phase: 'listening', fraction: clamp(e.seconds / total) })
      const { turns, voices } = p.fake ? await fakeVoices(spans, total, onProgress) : await p.tellApart({ file, helper: p.helper(), embedding, spans }, onProgress, signal)
      // stopped for a recording: the queue runs it again from the start afterwards
      signal.throwIfAborted()
      // read again: the person may have named someone while this ran, and theirs stands
      const lines = them(id)
      if (p.store.meeting(id)?.state === 'recording') return
      const named = nameVoices(lines, turns, voices)
      if (named.length) {
        p.store.setSegmentSpeakers(named)
        for (const name of new Set(named.map(n => n.speaker))) p.store.speakerOrder(id, name)
        p.changed(id)
      }
      // counts only: main.log is pasted into public issues
      log(`voices: ${voices} told apart in ${Math.round((Date.now() - started) / 1000)} s, ${named.length} of ${lines.length} lines of the other side named`)
    } finally {
      // also when stopped: no bar while it waits for its next turn
      if (now.has(id)) tell({ meetingId: id, phase: 'done' })
    }
  }

  /** tells the voices of a finished meeting apart (once at a time); resolves when its lines have their names, or it gave up. Never rejects */
  const run = (id: string): Promise<void> => {
    if (p.off || !p.on()) return Promise.resolve()
    const pending = runs.get(id)
    if (pending) return pending
    const job = Promise.resolve().then(() => p.before?.(id)).catch(e => console.error('voices: waiting before the pass failed', e))
      .then(() => (due(id) ? p.queue.enqueue(signal => pass(id, signal), 'voices', id) : undefined))
      .catch(e => console.error('voices: telling the voices apart failed', e))
      .finally(() => { runs.delete(id) })
    runs.set(id, job)
    return job
  }

  return {
    run,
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
