export type LlmProviderKind = 'local' | 'openai-compat'

export type LlmProviderConfig = {
  kind: LlmProviderKind
  baseUrl?: string
  model?: string
  hasKey?: boolean
  localModelId?: string
}

export type LlmProviderInput = {
  kind: LlmProviderKind
  baseUrl?: string
  model?: string
  /** undefined keeps any saved key; '' removes it */
  apiKey?: string
  localModelId?: string
}

export type LlmTestResult = {
  ok: boolean
  error?: string
  model?: string
  latencyMs?: number
}

export type LocalModelCatalogEntry = {
  id: string
  name: string
  sizeBytes?: number
  installed: boolean
  active: boolean
  recommended?: boolean
}

export const isLlmProviderKind = (value: unknown): value is LlmProviderKind =>
  value === 'local' || value === 'openai-compat'
