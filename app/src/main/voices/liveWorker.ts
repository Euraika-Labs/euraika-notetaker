import { LineVoices } from './liveLines'
import type { Engine } from './run'
import { sherpaEngine } from './sherpa'

/**
 * Experimental speaker labels during a call, in a utility process of its own for one meeting: started at the first
 * pass (the speech models are up by then: there are lines), killed when the meeting stops. Each pass brings the audio
 * of the new lines; their embeddings stay here, and nothing about a voice is kept after the process ends.
 */
export type LiveRequest = { type: 'pass'; embedding: string; clips: Array<{ id: number; samples: Float32Array }> }
export type LiveEvent =
  | { type: 'pass'; embedded: number; cached: number; voices: number; lines: Array<[number, number]> }
  | { type: 'error'; message: string }

// two threads: the speech models are transcribing the call on the others
const THREADS = 2
const heard = new LineVoices()
let engine: Engine | undefined

process.parentPort.on('message', ({ data }: { data: LiveRequest }) => {
  const send = (e: LiveEvent) => process.parentPort.postMessage(e)
  try {
    engine ??= sherpaEngine(data.embedding, THREADS)
    const embedded = heard.add(data.clips, engine)
    send({ type: 'pass', embedded, cached: heard.size, ...heard.group() })
  } catch (e) {
    send({ type: 'error', message: e instanceof Error ? e.message : String(e) })
  }
})
