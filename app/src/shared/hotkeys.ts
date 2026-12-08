export type HotkeyAction = 'toggleRecording' | 'togglePause' | 'toggleMute' | 'bookmark'

export const HOTKEY_ACTIONS: readonly HotkeyAction[] = ['toggleRecording', 'togglePause', 'toggleMute', 'bookmark'] as const

export type HotkeysConfig = Partial<Record<HotkeyAction, string>>

export type MeetingBookmark = {
  id: string
  meetingId: string
  atMs: number
  label: string
  createdAt: number
}

export const isHotkeyAction = (value: unknown): value is HotkeyAction =>
  typeof value === 'string' && (HOTKEY_ACTIONS as readonly string[]).includes(value)
