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

  it('shares no notes at all when a <mine> tag is unmatched, nested or half written, but still the transcript', () => {
    for (const bad of ['- a <mine>open', '- a</mine> b', '- <mine>x <mine>y</mine> z</mine>', '- <mine>x</mine> <mine', '- <MINE>x</mine>', '- <mine >x</mine>']) {
      expect(Object.keys(chatiooParts(`## Decisions\n- Ship\n## Next steps\n- Do\n## T\n${bad}`, [seg(1, 'Hello')]))).toEqual(['transcript'])
    }
    expect(Object.keys(chatiooParts('- <mine>a</mine> b <mine>c</mine>', []))).toEqual(['summary'])
  })

  it('leaves My notes, Private notes, Mijn notities and Transcript sections out of every part', () => {
    const md = '## Launch\n- Public point\n## My notes\n- secret one\n### Sub heading\n- secret two\n## Decisions\n- Ship it\n## Private notes\n- secret three\n## Mijn notities\n- secret four\n## Transcript\n- spoken words\n## Next steps\n- Do it\n# Wrap up\n- Public end'
    const p = chatiooParts(md, [])
    expect(p.summary).toBe('Launch\n• Public point\nWrap up\n• Public end')
    expect(p.decisions).toBe('• Ship it')
    expect(p.actions).toBe('• Do it')
    expect(JSON.stringify(p)).not.toMatch(/secret|spoken/)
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
