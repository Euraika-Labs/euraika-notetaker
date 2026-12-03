/** The sidebar's width, dragged at its edge and kept for the next visit. */
export const SIDEBAR_WIDTH = { min: 180, max: 420, initial: 208, step: 16 } as const

const sidebarWidthKey = 'workspace.sidebarWidth'

export const clampSidebarWidth = (width: number): number =>
  Math.round(Math.min(SIDEBAR_WIDTH.max, Math.max(SIDEBAR_WIDTH.min, width)))

export function readSidebarWidth(): number {
  try {
    const saved = Number(window.localStorage.getItem(sidebarWidthKey))
    return saved ? clampSidebarWidth(saved) : SIDEBAR_WIDTH.initial
  } catch { return SIDEBAR_WIDTH.initial }
}
export function saveSidebarWidth(width: number) {
  try { window.localStorage.setItem(sidebarWidthKey, String(clampSidebarWidth(width))) } catch { /* The width still holds for this visit. */ }
}

/** The width a key on the splitter asks for; undefined for keys it doesn't use. Left and right swap in right-to-left. */
export function sidebarWidthForKey(width: number, key: string, rtl: boolean): number | undefined {
  const wider = rtl ? 'ArrowLeft' : 'ArrowRight', narrower = rtl ? 'ArrowRight' : 'ArrowLeft'
  if (key === wider) return clampSidebarWidth(width + SIDEBAR_WIDTH.step)
  if (key === narrower) return clampSidebarWidth(width - SIDEBAR_WIDTH.step)
  if (key === 'Home') return SIDEBAR_WIDTH.min
  if (key === 'End') return SIDEBAR_WIDTH.max
  return undefined
}
