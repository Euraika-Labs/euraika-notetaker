import type { Llm } from '../notes/enhance'

export type FetchLike = (url: string, init?: RequestInit) => Promise<Response>

export type OpenAiCompatOptions = {
  baseUrl: string
  model: string
  apiKey?: string
  /** Effective context window in tokens (defaults to 32768) */
  contextSize?: number
  /** Request timeout in ms (defaults to 120_000) */
  timeoutMs?: number
  /** Optional custom fetch (e.g. Electron net.fetch or test mock) */
  fetchImpl?: FetchLike
}

export type RemoteModelsResult =
  | { ok: true; models: string[] }
  | { ok: false; error: string }

export type RemoteTestResult =
  | { ok: true; models: string[]; latencyMs: number; model?: string }
  | { ok: false; error: string }

const DEFAULT_CONTEXT_SIZE = 32_768
const DEFAULT_CHAT_TIMEOUT_MS = 120_000
const DEFAULT_DISCOVERY_TIMEOUT_MS = 10_000

/**
 * Validates and normalizes an OpenAI-compatible base URL.
 * Accepts http:// or https:// only, rejects embedded credentials and malformed URLs,
 * and strips trailing slashes.
 */
export function normalizeBaseUrl(raw: string): { ok: true; url: string } | { ok: false; error: string } {
  const trimmed = raw.trim()
  if (!trimmed) return { ok: false, error: 'Base URL is required.' }
  let parsed: URL
  try {
    parsed = new URL(trimmed)
  } catch {
    return { ok: false, error: 'Enter a valid URL starting with http:// or https://.' }
  }
  if (parsed.protocol !== 'http:' && parsed.protocol !== 'https:') {
    return { ok: false, error: 'Base URL must use http:// or https://.' }
  }
  if (parsed.username || parsed.password) {
    return { ok: false, error: 'Base URL must not contain embedded credentials.' }
  }
  return { ok: true, url: parsed.href.replace(/\/+$/, '') }
}

/**
 * Resolves an endpoint path against a normalized base URL.
 * Handles both `http://host:11434` and `http://host:11434/v1` cleanly without duplicating `/v1`.
 */
export function endpointUrl(normalizedBaseUrl: string, v1Path: string): string {
  const cleanPath = v1Path.startsWith('/') ? v1Path : `/${v1Path}`
  if (/\/v1$/i.test(normalizedBaseUrl)) {
    return `${normalizedBaseUrl}${cleanPath}`
  }
  return `${normalizedBaseUrl}/v1${cleanPath}`
}

/** Resolves Ollama's native `/api/tags` endpoint from either `http://host:11434` or `http://host:11434/v1`. */
export function ollamaTagsUrl(normalizedBaseUrl: string): string {
  const root = normalizedBaseUrl.replace(/\/v1$/i, '')
  return `${root}/api/tags`
}

function buildHeaders(apiKey?: string, json = false): Record<string, string> {
  const headers: Record<string, string> = {}
  if (json) headers['Content-Type'] = 'application/json'
  if (apiKey?.trim()) headers['Authorization'] = `Bearer ${apiKey.trim()}`
  return headers
}

function combineSignals(timeoutMs: number, external?: AbortSignal): { signal: AbortSignal; cleanup: () => void } {
  const controller = new AbortController()
  const timer = setTimeout(() => controller.abort(new Error(`Request timed out after ${timeoutMs} ms`)), timeoutMs)
  const onExternal = () => controller.abort(external?.reason ?? new Error('Aborted'))
  if (external) {
    if (external.aborted) {
      clearTimeout(timer)
      controller.abort(external.reason ?? new Error('Aborted'))
    } else {
      external.addEventListener('abort', onExternal, { once: true })
    }
  }
  return {
    signal: controller.signal,
    cleanup: () => {
      clearTimeout(timer)
      external?.removeEventListener('abort', onExternal)
    },
  }
}

/** Safe error message that never leaks secrets or raw headers. */
function safeErrorMessage(err: unknown): string {
  if (err instanceof Error) return err.message || 'Request failed'
  return String(err || 'Request failed')
}

/** Rough token estimator (~4 chars per token) matching OpenAI/BPE rules of thumb without needing a local tokenizer. */
export function estimateTokens(text: string): number {
  if (!text) return 0
  return Math.max(1, Math.ceil(text.length / 4))
}

/**
 * Lists available models from an OpenAI-compatible server (`GET {baseUrl}/v1/models`).
 * If that fails or returns no models, falls back to Ollama's `GET {baseUrl}/api/tags`.
 */
export async function listRemoteModels(
  baseUrl: string,
  apiKey?: string,
  fetchImpl: FetchLike = fetch,
  timeoutMs = DEFAULT_DISCOVERY_TIMEOUT_MS,
): Promise<RemoteModelsResult> {
  const norm = normalizeBaseUrl(baseUrl)
  if (!norm.ok) return norm

  const headers = buildHeaders(apiKey)
  let primaryError: string | undefined

  // 1. Standard OpenAI-compatible /v1/models
  const v1 = combineSignals(timeoutMs)
  try {
    const res = await fetchImpl(endpointUrl(norm.url, '/models'), {
      method: 'GET',
      headers,
      signal: v1.signal,
    })
    if (res.ok) {
      const data = (await res.json()) as { data?: Array<{ id?: unknown }>; models?: Array<{ id?: unknown; name?: unknown }> }
      const fromData = Array.isArray(data?.data)
        ? data.data.map((m) => (typeof m?.id === 'string' ? m.id.trim() : '')).filter(Boolean)
        : []
      const fromModels = Array.isArray(data?.models)
        ? data.models.map((m) => (typeof m?.id === 'string' ? m.id.trim() : typeof m?.name === 'string' ? m.name.trim() : '')).filter(Boolean)
        : []
      const models = [...new Set([...fromData, ...fromModels])]
      if (models.length > 0) return { ok: true, models }
    } else {
      primaryError = `HTTP ${res.status} from /v1/models`
    }
  } catch (err) {
    primaryError = safeErrorMessage(err)
  } finally {
    v1.cleanup()
  }

  // 2. Ollama fallback: GET /api/tags
  const tags = combineSignals(timeoutMs)
  try {
    const res = await fetchImpl(ollamaTagsUrl(norm.url), {
      method: 'GET',
      headers,
      signal: tags.signal,
    })
    if (res.ok) {
      const data = (await res.json()) as { models?: Array<{ name?: unknown; model?: unknown }> }
      const models = Array.isArray(data?.models)
        ? [...new Set(data.models.map((m) => (typeof m?.name === 'string' ? m.name.trim() : typeof m?.model === 'string' ? m.model.trim() : '')).filter(Boolean))]
        : []
      return { ok: true, models }
    }
    if (!primaryError) primaryError = `HTTP ${res.status} from /api/tags`
  } catch (err) {
    if (!primaryError) primaryError = safeErrorMessage(err)
  } finally {
    tags.cleanup()
  }

  return { ok: false, error: primaryError ?? 'Could not list models from server.' }
}

/**
 * Tests reachability of an OpenAI-compatible server by listing its models and measuring round-trip latency.
 * If `model` is specified and models were returned, verifies that the requested model exists (or returns the list).
 */
export async function testRemoteConnection(
  baseUrl: string,
  model?: string,
  apiKey?: string,
  fetchImpl: FetchLike = fetch,
  timeoutMs = DEFAULT_DISCOVERY_TIMEOUT_MS,
): Promise<RemoteTestResult> {
  const norm = normalizeBaseUrl(baseUrl)
  if (!norm.ok) return norm

  const t0 = performance.now()
  const listed = await listRemoteModels(norm.url, apiKey, fetchImpl, timeoutMs)
  const latencyMs = Math.max(0, Math.round(performance.now() - t0))

  if (!listed.ok) return { ok: false, error: listed.error }

  const trimmedModel = model?.trim()
  if (trimmedModel && listed.models.length > 0 && !listed.models.includes(trimmedModel)) {
    return {
      ok: false,
      error: `Connected, but model "${trimmedModel}" was not found on the server.`,
    }
  }

  return {
    ok: true,
    models: listed.models,
    latencyMs,
    ...(trimmedModel ? { model: trimmedModel } : listed.models[0] ? { model: listed.models[0] } : {}),
  }
}

type ChatMessage = { role: 'user' | 'assistant' | 'system'; content: string }

function buildMessages(prompt: string, before?: string[]): ChatMessage[] {
  const msgs: ChatMessage[] = []
  if (before?.length) {
    for (let i = 0; i < before.length; i++) {
      msgs.push({ role: i % 2 === 0 ? 'user' : 'assistant', content: before[i] })
    }
  }
  msgs.push({ role: 'user', content: prompt })
  return msgs
}

/**
 * Parses an SSE stream from `/v1/chat/completions` (`stream: true`), invoking `onToken` for each content delta.
 * Also handles non-streaming JSON responses gracefully if a server ignores `stream: true`.
 */
async function readChatResponse(res: Response, onToken: (text: string) => void): Promise<string> {
  const contentType = res.headers.get('content-type') ?? ''

  // Fallback if server returned plain JSON instead of SSE
  if (contentType.includes('application/json') && !contentType.includes('text/event-stream')) {
    const json = (await res.json()) as {
      choices?: Array<{ message?: { content?: string }; text?: string }>
    }
    const text = json?.choices?.[0]?.message?.content ?? json?.choices?.[0]?.text ?? ''
    if (text) onToken(text)
    return text
  }

  if (!res.body) {
    const raw = await res.text()
    return parseSseText(raw, onToken)
  }

  const reader = res.body.getReader()
  const decoder = new TextDecoder()
  let buffer = ''
  let full = ''

  try {
    for (;;) {
      const { value, done } = await reader.read()
      if (done) break
      buffer += decoder.decode(value, { stream: true })

      let newlineIdx: number
      while ((newlineIdx = buffer.indexOf('\n')) !== -1) {
        const line = buffer.slice(0, newlineIdx).trim()
        buffer = buffer.slice(newlineIdx + 1)
        const token = extractSseDelta(line)
        if (token === 'DONE') return full
        if (token) {
          full += token
          onToken(token)
        }
      }
    }
    // Flush any remaining buffered line
    buffer += decoder.decode()
    for (const rawLine of buffer.split('\n')) {
      const token = extractSseDelta(rawLine.trim())
      if (token === 'DONE') break
      if (token) {
        full += token
        onToken(token)
      }
    }
  } finally {
    reader.releaseLock()
  }

  return full
}

function parseSseText(raw: string, onToken: (text: string) => void): string {
  let full = ''
  for (const line of raw.split('\n')) {
    const token = extractSseDelta(line.trim())
    if (token === 'DONE') break
    if (token) {
      full += token
      onToken(token)
    }
  }
  return full
}

function extractSseDelta(line: string): string | 'DONE' | null {
  if (!line || line.startsWith(':')) return null
  if (!line.startsWith('data:')) return null
  const payload = line.slice(5).trim()
  if (!payload) return null
  if (payload === '[DONE]') return 'DONE'
  try {
    const parsed = JSON.parse(payload) as {
      choices?: Array<{ delta?: { content?: string | null }; message?: { content?: string | null }; text?: string | null }>
    }
    const choice = parsed?.choices?.[0]
    const content = choice?.delta?.content ?? choice?.message?.content ?? choice?.text ?? null
    return typeof content === 'string' && content.length > 0 ? content : null
  } catch {
    return null
  }
}

/**
 * Creates an `Llm`-compatible adapter backed by any OpenAI-compatible HTTP endpoint
 * (Ollama, LM Studio, llama-server, vLLM, OpenAI, etc.).
 */
export function createOpenAiCompatLlm(opts: OpenAiCompatOptions, signal?: AbortSignal): Llm {
  const norm = normalizeBaseUrl(opts.baseUrl)
  if (!norm.ok) throw new Error(norm.error)
  const model = opts.model.trim()
  if (!model) throw new Error('Model name is required for OpenAI-compatible LLM.')

  const fetchImpl = opts.fetchImpl ?? fetch
  const timeoutMs = opts.timeoutMs ?? DEFAULT_CHAT_TIMEOUT_MS
  const contextSize = opts.contextSize ?? DEFAULT_CONTEXT_SIZE
  const url = endpointUrl(norm.url, '/chat/completions')

  return {
    contextSize,
    async count(texts: string[]): Promise<number[]> {
      return texts.map(estimateTokens)
    },
    async chat(prompt, onToken, chatOpts): Promise<string> {
      signal?.throwIfAborted()
      const messages = buildMessages(prompt, chatOpts?.before)
      const body: Record<string, unknown> = {
        model,
        messages,
        stream: true,
      }
      if (chatOpts?.maxTokens !== undefined) body.max_tokens = chatOpts.maxTokens
      if (chatOpts?.temperature !== undefined) body.temperature = chatOpts.temperature

      const { signal: reqSignal, cleanup } = combineSignals(timeoutMs, signal)
      try {
        const res = await fetchImpl(url, {
          method: 'POST',
          headers: buildHeaders(opts.apiKey, true),
          body: JSON.stringify(body),
          signal: reqSignal,
        })
        if (!res.ok) {
          let detail = ''
          try {
            const errBody = await res.text()
            if (errBody) detail = `: ${errBody.slice(0, 200)}`
          } catch { /* ignore body read error */ }
          throw new Error(`LLM server returned HTTP ${res.status}${detail}`)
        }
        return await readChatResponse(res, onToken)
      } finally {
        cleanup()
      }
    },
  }
}
