import { utilityProcess } from 'electron'
import { createRequire } from 'node:module'
import { dirname } from 'node:path'
import type { TellApart } from './index'
import type { LiveWorker } from './liveHook'
import type { LiveEvent } from './liveWorker'
import type { VoicesEvent } from './worker'

/**
 * Where sherpa-onnx's addon and the libraries beside it are on disk (outside app.asar, see asarUnpack), or undefined
 * when the package isn't there. Linux finds libonnxruntime.so through LD_LIBRARY_PATH; a Mac and Windows look next to
 * the addon by themselves.
 */
export function nativeDir(platform: string = process.platform, arch: string = process.arch, resolve: (id: string) => string = createRequire(import.meta.url).resolve): string | undefined {
  try {
    return dirname(resolve(`sherpa-onnx-${platform === 'win32' ? 'win' : platform}-${arch}/package.json`)).replace(/app\.asar(?=[\\/])/, 'app.asar.unpacked')
  } catch { return undefined }
}

/** the worker's environment: Linux is told where the addon's libraries are */
export function workerEnv(env: NodeJS.ProcessEnv, platform: string = process.platform, dir = nativeDir(platform)): NodeJS.ProcessEnv {
  if (platform !== 'linux' || !dir) return env
  return { ...env, LD_LIBRARY_PATH: [dir, env.LD_LIBRARY_PATH].filter(Boolean).join(':') }
}

/**
 * One recording's voices told apart in a utility process of its own (worker.ts), gone when it is done. Stopped (a
 * recording started on a small Mac, the meeting deleted): the process is killed and this rejects.
 * workerPath: the worker's bundle (out/main/voices.js).
 */
export const voicesProcess = (workerPath: string, log: (msg: string) => void = (s) => console.info(s)): TellApart => (request, onProgress, signal) => new Promise((resolve, reject) => {
  if (signal.aborted) { reject(new Error('stopped')); return }
  const proc = utilityProcess.fork(workerPath, [], { serviceName: 'Yogurt Voices', env: workerEnv(process.env) })
  let done = false, logged = 0
  const end = (fn: () => void) => { if (done) return; done = true; signal.removeEventListener('abort', stop); proc.kill(); fn() }
  const stop = () => end(() => reject(new Error('stopped')))
  signal.addEventListener('abort', stop)
  proc.on('message', (e: VoicesEvent) => {
    if (e.type === 'progress' || e.type === 'grouping') {
      onProgress(e)
      if (e.type === 'progress' && e.seconds - logged >= 600) { logged = e.seconds; log(`voices: ${Math.round(e.seconds / 60)} min read`) }
      return
    }
    if (e.type === 'result') end(() => resolve(e))
    else end(() => reject(new Error(e.message)))
  })
  proc.on('exit', code => end(() => reject(new Error(`the voices process ended (${code})`))))
  proc.postMessage(request)
})

/**
 * The process that listens during one meeting for the experimental live labels (liveWorker.ts): one pass at a time.
 * workerPath: its bundle (out/main/voicesLive.js).
 */
export const liveProcess = (workerPath: string) => (): LiveWorker => {
  const proc = utilityProcess.fork(workerPath, [], { serviceName: 'Yogurt Live Voices', env: workerEnv(process.env) })
  let waiting: { resolve(e: Extract<LiveEvent, { type: 'pass' }>): void; reject(e: Error): void } | undefined
  const fail = (e: Error) => { waiting?.reject(e); waiting = undefined }
  proc.on('message', (e: LiveEvent) => {
    if (e.type === 'pass') { waiting?.resolve(e); waiting = undefined } else fail(new Error(e.message))
  })
  proc.on('exit', code => fail(new Error(`the live voices process ended (${code})`)))
  return {
    pass: (request) => new Promise((resolve, reject) => {
      if (waiting) { reject(new Error('a pass is already running')); return }
      waiting = { resolve, reject }
      proc.postMessage(request)
    }),
    stop: () => { fail(new Error('stopped')); proc.kill() },
  }
}
