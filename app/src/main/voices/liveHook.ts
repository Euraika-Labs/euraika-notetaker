import type { Store } from '../store'
import { inRoom, micBlank } from '../../shared/micVoice'
import { afterCall, fixedBy, liveLabels, newClips, RecentAudio, skipReason, stableNumbers, type LiveLine } from './live'
import type { LiveEvent, LiveRequest } from './liveWorker'

/**
 * Experimental (Settings can turn it off): while a meeting records with live transcription, the other side's unnamed
 * lines get provisional Speaker 1, 2… labels every PASS_MS (live.ts has the steps). While nothing comes from a call
 * (a room on one microphone) the mic's lines get them instead: every voice a number, nobody guessed to be "You". It only ever listens to
 * a copy of the audio and reads saved lines, so recording and transcription never wait for it; a pass is skipped while
 * the one before runs or transcription is behind. When the meeting stops its process goes, its labels are taken off
 * again, and the pass after the meeting names the lines from the whole recording.
 */
export const PASS_MS = 25_000

/** the process that listens for one meeting (process.ts liveProcess); pass rejects when it failed or was stopped */
export type LiveWorker = { pass(request: LiveRequest): Promise<Extract<LiveEvent, { type: 'pass' }>>; stop(): void }

type Track = 'me' | 'them'
type Session = {
  audio: Record<Track, RecentAudio>
  /** the side being told apart: the mic's while the meeting is a room, the other side's on a call */
  track: Track
  worker?: LiveWorker
  timer?: NodeJS.Timeout
  running: boolean
  /** lines whose audio went to the worker */
  sent: Set<number>
  /** line id → the voice number it had, and the next free one */
  numbers: Map<number, number>
  next: number
  /** the first number this recording may use (after the labels the meeting already had) */
  first: number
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
  onAudio: (fn: (meetingId: string, listen: (cb: (track: Track, ms: number, samples: Float32Array) => void) => void) => void) => unknown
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
  const side = (id: string, track: Track): LiveLine[] => p.store.segments(id).filter(s => s.track === track).map(s => ({ id: s.id, startMs: s.startMs, endMs: s.endMs, speaker: s.speaker }))
  const both = (id: string): LiveLine[] => p.store.segments(id).map(s => ({ id: s.id, startMs: s.startMs, endMs: s.endMs, speaker: s.speaker }))
  /** how a line of a side reads before anyone names it: the mic's as recorded, the other side's nothing */
  const blankOf = (track: Track) => (track === 'me' ? 'me' : null)
  /** the side to tell apart right now, from what this recording has heard so far */
  const trackNow = (id: string, s: Session): Track => (inRoom(p.store.segments(id).filter(x => !s.prior.has(x.id))) ? 'me' : 'them')
  /** the meeting turned from a room into a call, or back: the labels given so far come off and it starts over on the other side */
  const switchTo = (id: string, s: Session, track: Track) => {
    const back = afterCall(side(id, s.track), s.provisional, s.fixed, blankOf(s.track))
    if (back.length) { p.store.setSegmentSpeakers(back); p.changed(id) }
    log(`now ${track === 'me' ? 'a room: the microphone is told apart' : 'a call: the other side is told apart'} (${back.length} labels taken off)`)
    s.worker?.stop(); s.worker = undefined
    s.track = track; s.sent = new Set(); s.numbers = new Map(); s.provisional = new Map(); s.next = s.first
  }

  const pass = async (id: string, s: Session) => {
    const embedding = p.model()
    if (!embedding) return
    if (s.running) { log('skipped: the pass before is still running'); return }
    const track = trackNow(id, s)
    if (track !== s.track) switchTo(id, s, track)
    const room = track === 'me'
    const lines = side(id, track).filter(l => !s.prior.has(l.id))
    const clips = newClips(lines, s.sent, s.audio[track])
    const skip = skipReason({ running: s.running, backlogMs: p.backlogMs(), clips: clips.length })
    if (skip) { if (clips.length) log(`skipped: ${skip}`); return }
    s.running = true
    const started = Date.now()
    try {
      s.worker ??= p.start()
      for (const c of clips) s.sent.add(c.id)
      const r = await s.worker.pass({ type: 'pass', embedding, clips })
      // stopped, or another recording of it began, while it listened
      if (sessions.get(id) !== s || s.track !== track) return
      // read again: names from the call app or the person may have come meanwhile, and they stand
      const now = side(id, track).filter(l => !s.prior.has(l.id))
      const startOf = new Map(now.map(l => [l.id, l.startMs]))
      const grouped = r.lines.filter(([lineId]) => startOf.has(lineId))
      const { numberOf, next } = stableNumbers(grouped, s.numbers, lineId => startOf.get(lineId)!, s.next)
      s.next = next
      const labels = liveLabels(now, grouped, r.voices, numberOf, s.provisional, room ? { open: micBlank } : {})
      if (labels.length) {
        p.store.setSegmentSpeakers(labels)
        for (const l of labels) s.provisional.set(l.id, l.speaker)
        for (const name of new Set(labels.map(l => l.speaker))) p.store.speakerOrder(id, name)
        p.changed(id)
      }
      s.failed = 0
      log(`pass (${room ? 'room, microphone' : 'call, other side'}): ${r.embedded} lines embedded (${r.cached} so far), ${r.voices} voices found, ${labels.length} labels changed, ${Date.now() - started} ms`)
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
    const s: Session = { audio: { me: new RecentAudio(), them: new RecentAudio() }, track: 'them', running: false, sent: new Set(), numbers: new Map(), next: 1, provisional: new Map(), fixed: new Map(), prior: new Set(), failed: 0, first: 1 }
    const before = both(m.id)
    for (const l of before) s.prior.add(l.id)
    // numbers go on after the labels the meeting already has
    s.next = Math.max(0, ...before.map(l => Number(/^Speaker (\d+)$/.exec(l.speaker ?? '')?.[1] ?? 0))) + 1
    s.first = s.next
    sessions.set(m.id, s)
    s.timer = setInterval(() => { void pass(m.id, s) }, p.passMs ?? PASS_MS)
    s.timer.unref?.()
    log('on for this meeting')
  })
  p.onAudio((id, listen) => {
    listen((track, ms, samples) => {
      // a copy into the buffer and nothing else: the recorder and transcription never wait on this
      try { sessions.get(id)?.audio[track].push(ms, samples) } catch { /* never the recorder's problem */ }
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
      const back = afterCall(side(m.id, s.track), s.provisional, s.fixed, blankOf(s.track))
      if (back.length) { p.store.setSegmentSpeakers(back); p.changed(m.id) }
      log(`meeting over: ${s.provisional.size} provisional labels, ${back.filter(b => b.speaker === blankOf(s.track)).length} taken off for the pass after the meeting, ${s.fixed.size} names set by hand kept`)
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
      const before = both(id)
      const result = change()
      for (const [lineId, name] of fixedBy(before, both(id))) { s.fixed.set(lineId, name); s.provisional.delete(lineId) }
      return result
    },
    /** resolves once a stopped meeting's provisional labels are off: the pass after the meeting waits for it */
    finished: (id: string): Promise<void> => finishing.get(id) ?? Promise.resolve(),
    /** one pass now (tests) */
    passNow: (id: string): Promise<void> => { const s = sessions.get(id); return s ? pass(id, s) : Promise.resolve() },
  }
}
export type LiveVoices = ReturnType<typeof hookLiveVoices>
