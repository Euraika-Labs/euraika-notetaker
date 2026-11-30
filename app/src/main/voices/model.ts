import type { CatalogVoices } from '@yogurt/picker'
import { join } from 'node:path'
import { ensureFile, fileNameFor, isVerified, type DownloadDeps } from '../downloader'

/** a failed download is tried again after a minute, five, then every ten (it picks up where it stopped) */
const RETRY_MS = [60_000, 5 * 60_000, 10 * 60_000]

/**
 * The voice model (the catalog's `voices`): fetched in the background once recording works, like the other models
 * that come after the first one, and checked against its pinned sha256. Meetings that end before it is in are not
 * told apart. Nothing is fetched while telling speakers apart is off.
 */
export function voiceModel(p: {
  /** left out: this catalog has no voice model, and nobody is told apart */
  item: CatalogVoices | undefined
  /** the models folder; the file goes in its voices folder */
  dir: string
  download: DownloadDeps
  /** telling speakers apart is on in Settings */
  on: () => boolean
  /** fake mode only: treat the file as having this hash */
  sha256Override?: string
  retryMs?: number[]
  log?: (msg: string) => void
}) {
  const log = p.log ?? ((s: string) => console.info(s))
  const dir = join(p.dir, 'voices')
  const fileName = p.item && fileNameFor(p.item.url)
  const sha = p.sha256Override ?? p.item?.sha256
  const path = () => (fileName && isVerified(dir, fileName, sha) ? join(dir, fileName) : undefined)
  let fetching: Promise<void> | undefined
  return {
    /** where the model is, once it is downloaded and checked */
    path,
    /** downloads it unless it is here, off, or already on its way; resolves when it is in (or there is nothing to do) */
    ensure(): Promise<void> {
      const item = p.item
      if (!item || !fileName || !sha || !p.on() || path()) return Promise.resolve()
      return fetching ??= (async () => {
        const waits = p.retryMs ?? RETRY_MS
        log(`voices: downloading the voice model ${fileName} (${Math.round(item.bytes / 1e6)} MB)`)
        for (let i = 0; ; i++) {
          try { await ensureFile({ url: item.url, sha256: sha, sizeGB: item.bytes / 1e9, dir, fileName }, p.download); log('voices: the voice model is in'); return } catch (err) {
            console.warn('the voice model did not download yet, trying again', err)
          }
          await new Promise((r) => setTimeout(r, waits[Math.min(i, waits.length - 1)]))
          if (!p.on()) return
        }
      })().finally(() => { fetching = undefined })
    },
  }
}
export type VoiceModel = ReturnType<typeof voiceModel>
