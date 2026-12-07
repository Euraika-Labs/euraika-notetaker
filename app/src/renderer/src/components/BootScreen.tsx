import { useEffect, useId, useState } from 'react'
import { BOOT } from '../../../shared/onboarding'
import mark from '../assets/euraika-mark.png'
import markOnLight from '../assets/euraika-mark-light.png'

/**
 * While Euraika-Notetaker starts: the official mark with a soft light passing over it. It fades in only after
 * BOOT.showAfterMs from the page's start (not from this mount), so a quick start never flashes it.
 */
export function BootScreen() {
  const id = useId().replace(/:/g, '')
  const delay = Math.max(0, BOOT.showAfterMs - performance.now())
  return (
    <div data-testid="boot-screen" className="boot-screen" style={{ animationDelay: `${delay}ms` }} role="status" aria-label="Euraika-Notetaker">
      <svg width={52} height={52} viewBox="0 0 100 100" aria-hidden="true" className="boot-mark">
        <defs>
          <mask id={`${id}-mark`} maskUnits="userSpaceOnUse" x="0" y="0" width="100" height="100" style={{ maskType: 'alpha' }}>
            <image href={mark} x="0" y="0" width="100" height="100" />
          </mask>
          <linearGradient id={`${id}-band`} x1="0" x2="1" y1="0" y2="0">
            <stop offset="0" stopColor="#fff" stopOpacity="0" />
            <stop offset=".5" stopColor="#fff" stopOpacity=".55" />
            <stop offset="1" stopColor="#fff" stopOpacity="0" />
          </linearGradient>
        </defs>
        <image className="mark-on-light" href={markOnLight} x="0" y="0" width="100" height="100" />
        <image className="mark-on-dark" href={mark} x="0" y="0" width="100" height="100" />
        <rect className="boot-band" x="-70" y="-10" width="60" height="120" fill={`url(#${id}-band)`} mask={`url(#${id}-mark)`} />
      </svg>
    </div>
  )
}

/** The existing native material sits behind the whole window. Only expose it during launch. */
export function MacLaunch({ active }: { active: boolean }) {
  const [showMark, setShowMark] = useState(() => performance.now() >= BOOT.showAfterMs)
  useEffect(() => {
    if (!active || showMark) return
    const timer = setTimeout(() => setShowMark(true), Math.max(0, BOOT.showAfterMs - performance.now()))
    return () => clearTimeout(timer)
  }, [active, showMark])
  return <div className="mac-launch" data-active={active || undefined} aria-hidden={!active || undefined}
    data-testid={active ? 'boot-screen' : undefined} role="status" aria-label="Euraika-Notetaker">
    {showMark && <picture className="contents"><source media="(prefers-color-scheme: dark)" srcSet={mark} /><img src={markOnLight} width={52} height={52} aria-hidden="true" className="mac-launch-mark" /></picture>}
  </div>
}
