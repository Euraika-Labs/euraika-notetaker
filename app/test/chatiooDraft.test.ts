import { describe, expect, it } from 'vitest'
import { CHATIOO_MAX_BYTES, chatiooFile, chatiooParts } from '../src/shared/chatiooDraft'
import type { Segment } from '../src/shared/types'

// synthetic text only
const seg = (id: number, text: string, extra: Partial<Segment> = {}): Segment => ({ id, startMs: id * 1000, endMs: id * 1000 + 900, text, ...extra } as Segment)
const notes = '## Launch\n- The site goes live on Tuesday.\n- <mine>Private worry about the budget</mine>\n- <mine>Another private line</mine>\n## Decisions\n- Ship on Tuesday.\n## Next steps\n- **Bo Park:** Write the release notes.\n'

describe('Share with Chatioo file', () => {
  it('splits the enhanced notes and leaves the private words out', () => {
    const p = chatiooParts(notes, [seg(1, 'Hello synthetic world')])
    expect(Object.keys(p).sort()).toEqual(['actions', 'decisions', 'summary', 'transcript'])
    expect(p.summary).toContain('The site goes live on Tuesday.')
    expect(p.summary).not.toMatch(/private|budget|Ship on Tuesday|release notes/i)
    expect(p.decisions).toBe('• Ship on Tuesday.')
    expect(p.actions).toBe('• Bo Park: Write the release notes.')
    expect(p.transcript).toContain('Hello synthetic world')
  })

  it('offers only parts with text', () => {
    expect(chatiooParts(null, [])).toEqual({})
    expect(Object.keys(chatiooParts('- <mine>only mine</mine>', [seg(1, '  ', { hidden: true })]))).toEqual([])
  })

  it('writes exactly the chosen parts in the fixed schema, nothing else', () => {
    const p = chatiooParts(notes, [seg(1, 'Hello')])
    const file = chatiooFile(p, ['transcript', 'decisions', 'bogus', 'transcript'])
    expect(JSON.parse(file)).toEqual({ format: 'chatioo-meeting-notes', version: 1, sections: { decisions: p.decisions, transcript: p.transcript } })
    expect(chatiooFile(p, [])).toBe('nothing')
    expect(chatiooFile({}, ['summary'])).toBe('nothing')
    expect(chatiooFile(p, 'summary')).toBe('nothing')
  })

  it('refuses a file over 5,000,000 bytes of UTF-8 and accepts one just under', () => {
    const wrap = (s: string) => Buffer.byteLength(JSON.stringify({ format: 'chatioo-meeting-notes', version: 1, sections: { transcript: s } }), 'utf8')
    const room = CHATIOO_MAX_BYTES - wrap('')
    expect(chatiooFile({ transcript: 'a'.repeat(room) }, ['transcript'])).not.toBe('toolarge')
    expect(chatiooFile({ transcript: 'a'.repeat(room + 1) }, ['transcript'])).toBe('toolarge')
    // bytes, not characters
    expect(chatiooFile({ transcript: 'é'.repeat(Math.floor(room / 2) + 1) }, ['transcript'])).toBe('toolarge')
  })
})
