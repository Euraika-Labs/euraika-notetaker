import { describe, expect, it } from 'vitest'
import { parseFilters, RECAP_QUESTION, SPEAKER_VERB } from '../src/main/library/filters'

const now = new Date(2026, 4, 13, 15).getTime() // a Wednesday
const day = (y: number, m: number, d: number) => new Date(y, m, d).getTime()

describe('multilingual ask filters', () => {
  it.each(['Vat samen wat er gebeurd is', 'Geef een samenvatting', 'Résume la réunion', 'Que s\'est-il passé hier', 'Zusammenfassung bitte', 'Was ist passiert', 'Dame un resumen', 'qué pasó ayer', 'what happened'])('recap: %s', (q) => {
    expect(RECAP_QUESTION.test(q)).toBe(true)
  })
  it('does not match recap words inside other words', () => expect(RECAP_QUESTION.test('presumen nothing')).toBe(false))
  it.each(['Wat zei Anna', 'Anna sagte nein', 'Anna a dit non', 'Qué dijo Anna', 'what did Anna say'])('speaker: %s', (q) => {
    expect(SPEAKER_VERB.test(q)).toBe(true)
  })
  it.each([
    ['wat is er vandaag besproken', day(2026, 4, 13), day(2026, 4, 14)],
    ['réunion aujourd\'hui', day(2026, 4, 13), day(2026, 4, 14)],
    ['was gestern besprochen wurde', day(2026, 4, 12), day(2026, 4, 13)],
    ['la reunión de ayer', day(2026, 4, 12), day(2026, 4, 13)],
    ['vergaderingen deze week', day(2026, 4, 11), day(2026, 4, 18)],
    ['reuniones de la semana pasada', day(2026, 4, 4), day(2026, 4, 11)],
    ['Besprechungen letzte Woche', day(2026, 4, 4), day(2026, 4, 11)],
  ])('dates: %s', (q, from, to) => {
    const f = parseFilters(q, { now, names: [] })
    expect([f.from, f.to]).toEqual([from, to])
  })
})
