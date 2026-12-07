import tile from '../../../../build/icons/128x128.png'
import mark from '../assets/euraika-mark.png'
import markOnLight from '../assets/euraika-mark-light.png'

/** The Euraika-Notetaker hexagon: navy faces on a light background, white on a dark one. */
export function Logo({ size = 28, className = '' }: { size?: number; className?: string }) {
  return <picture className="contents">
    <source media="(prefers-color-scheme: dark)" srcSet={mark} />
    <img data-testid="logo" role="img" aria-label="Euraika-Notetaker" src={markOnLight} width={size} height={size} className={`shrink-0 ${className}`} />
  </picture>
}

/** The mark with the public product name next to it. Sized by its height. */
export function Wordmark({ height = 32 }: { height?: number }) {
  return (
    <svg data-testid="wordmark" role="img" aria-label="Euraika-Notetaker" height={height} width={height * 8} viewBox="0 0 800 100" className="shrink-0 text-[#1C1C1E] dark:text-[#F2F2F3]">
      <image className="mark-on-light" href={markOnLight} x="0" y="0" width="100" height="100" />
      <image className="mark-on-dark" href={mark} x="0" y="0" width="100" height="100" />
      <text x="118" y="68" fill="currentColor" fontFamily="-apple-system, BlinkMacSystemFont, Segoe UI, sans-serif" fontSize="48" fontWeight="650" letterSpacing="-1.5">Euraika-Notetaker</text>
    </svg>
  )
}

/** The app tile used by the call prompt and its onboarding illustration. */
export function AppIcon({ className }: { className: string }) {
  return <picture className={className}>
    <source media="(prefers-color-scheme: dark)" srcSet="./prompt-icon-dark.png" />
    <img src={tile} alt="" className="size-full" />
  </picture>
}
