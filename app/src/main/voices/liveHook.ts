import type { Store } from '../store'
import { afterCall, fixedBy, liveLabels, newClips, RecentAudio, skipReason, stableNumbers, type LiveLine } from './live'
import type { LiveEvent, LiveRequest } from './liveWorker'

/**
 * Experimental, off unless turned on in Settings: while a meeting records with live transcription, the other side's
 * unnamed lines get provisional Speaker 1, 2… labels every PASS_MS (live.ts has the steps). It only ever listens to
 * a copy of the audio and reads saved lines, so recording and transcription never wait for it; a pass is skipped while
 * the one before runs or transcription is behind. When the meeting stops its process goes, its labels are taken off
 * again, and the pass after the meeting names the lines from the whole recording.
 */
export const PASS_MS = 25_000

/** the process that listens for one meeting (process.ts liveProcess); pass rejects when it failed or was stopped */
export type LiveWorker = { pass(request: LiveRequest): Promise<Extract<LiveEvent, { type: 'pass' }>>; stop(): void }

type Session = {
  audio: RecentAudio
  worker?: LiveWorker
  timer?: NodeJS.Timeout
  running: boolean
  /** lines whose audio went to the worker */
  sent: Set<number>
  /** line id → the voice number it had, and the next free one */
  numbers: Map<number, number>
  next: number
  /** line id → the label a pass wrote on it */
  provisional: Map<number, string>
  /** line id → the name the person gave it during the call */
  fixed: Map<number, string>
  /** this recording's lines only: one recorded on keeps the labels it had */
  prior: Set<number>
  failed: number
}

export function hookLiveVoices(p: {
  store: Pick<Store, 'meeting' | 'segments' | 'setSegmentSpeakers' | 'speakerOrder'>
  /** telling speakers apart and its live labels are both on in Settings */
  on: () => boolean
  /** the voice model's file once it is downloaded and checked */
  model: () => string | undefined
  /** the most audio waiting for transcription, in ms */
  backlogMs: () => number
  onStart: (fn: (m: { id: string; transcriptionDeferred?: boolean }) => void) => unknown
  onStop: (fn: (m: { id: string }) => void) => unknown
  /** the recorder's audio as it comes in: (meeting, listener for the other side's 16 kHz samples on meeting time) */
  onAudio: (fn: (meetingId: string, listen: (cb: (ms: number, samples: Float32Array) => void) => void) => void) => unknown
  start: () => LiveWorker
  /** the meeting's transcript and the call app's names are final */
  settled: (id: string) => Promise<void>
  /** labels changed: the window reads the lines again */
  changed: (id: string) => void
  passMs?: number
  log?: (msg: string) => void
}) {
  // LIVE-VOICES: one line a pass in main.log, to judge it on a real call (counts only, never names or words)
  const log = p.log ?? ((s: string) => console.info('LIVE-VOICES', s))
  const sessions = new Map<string, Session>()
  const finishing = new Map<string, Promise<void>>()
  const them = (id: string): LiveLine[] => p.store.segments(id).filter(s => s.track === 'them').map(s => ({ id: s.id, startMs: s.startMs, endMs: s.endMs, speaker: s.speaker }))

  const pass = async (id: string, s: Session) => {
    const embedding = p.model()
    if (!embedding) return
    const lines = them(id).filter(l => !s.prior.has(l.id))
    const clips = newClips(lines, s.sent, s.audio)
    const skip = skipReason({ running: s.running, backlogMs: p.backlogMs(), clips: clips.length })
    if (skip) { if (clips.length) log(`skipped: ${skip}`); return }
    s.running = true
    const started = Date.now()
    try {
      s.worker ??= p.start()
      for (const c of clips) s.sent.add(c.id)
      const r = await s.worker.pass({ type: 'pass', embedding, clips })
      // stopped, or another recording of it began, while it listened
      if (sessions.get(id) !== s) return
      // read again: names from the call app or the person may have come meanwhile, and they stand
      const now = them(id).filter(l => !s.prior.has(l.id))
      const startOf = new Map(now.map(l => [l.id, l.startMs]))
      const grouped = r.lines.filter(([lineId]) => startOf.has(lineId))
      const { numberOf, next } = stableNumbers(grouped, s.numbers, lineId => startOf.get(lineId)!, s.next)
      s.next = next
      const labels = liveLabels(now, grouped, r.voices, numberOf, s.provisional)
      if (labels.length) {
        p.store.setSegmentSpeakers(labels)
        for (const l of labels) s.provisional.set(l.id, l.speaker)
        for (const name of new Set(labels.map(l => l.speaker))) p.store.speakerOrder(id, name)
        p.changed(id)
      }
      s.failed = 0
      log(`pass: ${r.embedded} lines embedded (${r.cached} so far), ${r.voices} voices found, ${labels.length} labels changed, ${Date.now() - started} ms`)
    } catch (e) {
      if (sessions.get(id) !== s) return
      // a worker that keeps failing is left alone for the rest of the meeting; the pass after it is not affected
      log(`pass failed after ${Date.now() - started} ms: ${e instanceof Error ? e.message : String(e)}`)
      s.worker?.stop(); s.worker = undefined
      if (++s.failed >= 3) { clearInterval(s.timer); s.timer = undefined; log('stopped for this meeting after 3 failed passes') }
    } finally { s.running = false }
  }

  p.onStart((m) => {
    if (!p.on() || m.transcriptionDeferred || sessions.has(m.id)) return
    if (!p.model()) { log('off for this meeting: the voice model is not on this computer yet'); return }
    const s: Session = { audio: new RecentAudio(), running: false, sent: new Set(), numbers: new Map(), next: 1, provisional: new Map(), fixed: new Map(), prior: new Set(), failed: 0 }
    const before = them(m.id)
    for (const l of before) s.prior.add(l.id)
    // numbers go on after the labels the meeting already has
    s.next = Math.max(0, ...before.map(l => Number(/^Speaker (\d+)$/.exec(l.speaker ?? '')?.[1] ?? 0))) + 1
    sessions.set(m.id, s)
    s.timer = setInterval(() => { void pass(m.id, s) }, p.passMs ?? PASS_MS)
    s.timer.unref?.()
    log('on for this meeting')
  })
  p.onAudio((id, listen) => {
    listen((ms, samples) => {
      // a copy into the buffer and nothing else: the recorder and transcription never wait on this
      try { sessions.get(id)?.audio.push(ms, samples) } catch { /* never the recorder's problem */ }
    })
  })
  p.onStop((m) => {
    const s = sessions.get(m.id)
    if (!s) return
    sessions.delete(m.id)
    clearInterval(s.timer)
    // the voice model goes with the meeting
    s.worker?.stop(); s.worker = undefined
    const done = (async () => {
      await p.settled(m.id).catch(() => {})
      const back = afterCall(them(m.id), s.provisional, s.fixed)
      if (back.length) { p.store.setSegmentSpeakers(back); p.changed(m.id) }
      log(`meeting over: ${s.provisional.size} provisional labels, ${back.filter(b => b.speaker === null).length} taken off for the pass after the meeting, ${s.fixed.size} names set by hand kept`)
    })().catch(e => console.error('LIVE-VOICES', 'tidying up after the meeting failed', e)).finally(() => { if (finishing.get(m.id) === done) finishing.delete(m.id) })
    finishing.set(m.id, done)
  })

  return {
    /** live labels are being given in this meeting: who spoke may be fixed while it records */
    active: (id: string): boolean => sessions.has(id),
    /** the person changes who spoke during the call: run their change through this, so it is remembered as theirs */
    fixing<T>(id: string, change: () => T): T {
      const s = sessions.get(id)
      if (!s) return change()
      const before = them(id)
      const result = change()
      for (const [lineId, name] of fixedBy(before, them(id))) { s.fixed.set(lineId, name); s.provisional.delete(lineId) }
      return result
    },
    /** resolves once a stopped meeting's provisional labels are off: the pass after the meeting waits for it */
    finished: (id: string): Promise<void> => finishing.get(id) ?? Promise.resolve(),
    /** one pass now (tests) */
    passNow: (id: string): Promise<void> => { const s = sessions.get(id); return s ? pass(id, s) : Promise.resolve() },
  }
}
export type LiveVoices = ReturnType<typeof hookLiveVoices>
