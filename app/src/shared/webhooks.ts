export type WebhookConfig = {
  id: string
  url: string
  enabled: boolean
  hasSecret: boolean
  lastStatus?: 'ok' | 'error'
  lastError?: string
  lastAt?: number
}

export type WebhookInput = {
  url: string
  enabled?: boolean
  secret?: string
}

export type WebhookPatch = {
  url?: string
  enabled?: boolean
  secret?: string
}

/** Accepts only http:// and https:// URLs with a non-empty host. */
export function isValidWebhookUrl(raw: unknown): raw is string {
  if (typeof raw !== 'string') return false
  const trimmed = raw.trim()
  if (!trimmed || trimmed.length > 2048) return false
  try {
    const parsed = new URL(trimmed)
    return (parsed.protocol === 'http:' || parsed.protocol === 'https:') && Boolean(parsed.hostname) && !parsed.username && !parsed.password
  } catch {
    return false
  }
}
