import { readFileSync, renameSync, writeFileSync } from 'node:fs'

/**
 * The meetings whose voices were told apart, in a small file in the profile: each is done once without being asked,
 * also ones recorded before this existed. Ids only.
 */
export function passedMeetings(file: string) {
  let ids: Set<string>
  try { const raw: unknown = JSON.parse(readFileSync(file, 'utf8')); ids = new Set(Array.isArray(raw) ? raw.filter((x): x is string => typeof x === 'string') : []) } catch { ids = new Set() }
  return {
    has: (id: string) => ids.has(id),
    add(id: string) {
      if (ids.has(id)) return
      ids.add(id)
      // write-then-rename, so a crash never leaves half a file
      try { writeFileSync(file + '.tmp', JSON.stringify([...ids])); renameSync(file + '.tmp', file) } catch (e) { console.warn('voices: could not note that a meeting was told apart', e) }
    },
  }
}
