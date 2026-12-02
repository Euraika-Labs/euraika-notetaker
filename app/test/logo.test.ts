import { readFileSync } from 'node:fs'
import { join } from 'node:path'
import { createElement } from 'react'
import { renderToStaticMarkup } from 'react-dom/server'
import { expect, it } from 'vitest'
import { Logo, Wordmark } from '../src/renderer/src/components/Logo'

const svg = (name: string) => readFileSync(join(import.meta.dirname, '../build', name), 'utf8')

it('uses the official Euraika mark and public name in the renderer and packaging', () => {
  expect(svg('logo.svg')).toContain('id="BLUE"')
  expect(svg('logo.svg')).toContain('id="GOLD"')
  expect(svg('icon.svg')).toContain('icons/1024x1024.png')
  expect(svg('wordmark.svg')).toContain('euraika-mark.png')
  expect(svg('wordmark.svg')).toContain('Euraika-Notetaker')
  const lockup = renderToStaticMarkup(createElement(Wordmark, { height: 22 }))
  expect(lockup).toContain('viewBox="0 0 800 100"')
  expect(lockup).toContain('aria-label="Euraika-Notetaker"')
  expect(lockup).toContain('<image')
  expect(lockup).toContain('>Euraika-Notetaker</text>')
})

it('keeps the official mark square at every requested renderer size', () => {
  const corner = renderToStaticMarkup(createElement(Logo, { size: 18, className: 'corner-brand' }))
  expect(corner).toContain('data-testid="logo"')
  expect(corner).toContain('width="18" height="18"')
  expect(corner).toContain('aria-label="Euraika-Notetaker"')
  expect(corner).toContain('euraika-mark')
  expect(corner).toContain('corner-brand')
  const png = readFileSync(join(import.meta.dirname, '../build/icons/1024x1024.png'))
  expect([png.readUInt32BE(16), png.readUInt32BE(20)]).toEqual([1024, 1024])
})
