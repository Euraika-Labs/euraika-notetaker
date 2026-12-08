import type { Catalog } from '@euraika-notetaker/picker'
import { ipcMain } from 'electron'
import { join } from 'node:path'
import {
  isLlmProviderKind,
  type LlmProviderConfig,
  type LlmProviderInput,
  type LlmTestResult,
  type LocalModelCatalogEntry,
} from '../../shared/llmProvider'
import { fileNameFor, isVerified } from '../downloader'
import type { Llm } from '../notes/enhance'
import { loadSettings, updateSettings, type Settings } from '../settings'
import {
  createOpenAiCompatLlm,
  listRemoteModels,
  normalizeBaseUrl,
  testRemoteConnection,
  type FetchLike,
} from './openaiCompat'

export type SealFn = (plaintext: string) => string | undefined
export type OpenFn = (ciphertext: string) => string | undefined

export type HookLlmProviderDeps = {
  settingsFile: string
  /** Encrypts a secret (e.g. Electron safeStorage) to a storable string; returns undefined if keychain unavailable */
  seal: SealFn
  /** Decrypts a stored secret; returns undefined if unavailable or invalid */
  open: OpenFn
  /** Bundled or loaded model catalog */
  catalog: Catalog
  /** Optional models directory to check which catalog models are already installed on disk */
  modelsDir?: string
  /** Optional fake-mode sha256 override for installation checks */
  sha256Override?: string
  /** Optional callback invoked after settings change (e.g. to unload cached local model or notify listeners) */
  onConfigChanged?: (config: LlmProviderConfig) => void
  /** Optional custom fetch (e.g. Electron net.fetch) */
  fetchImpl?: FetchLike
}

/** Reads the renderer-safe LLM provider config from settings (never exposes raw API keys). */
export function readLlmProviderConfig(s: Settings): LlmProviderConfig {
  const kind = isLlmProviderKind(s.llmProvider) ? s.llmProvider : 'local'
  return {
    kind,
    ...(s.llmBaseUrl ? { baseUrl: s.llmBaseUrl } : {}),
    ...(s.llmRemoteModel ? { model: s.llmRemoteModel } : {}),
    hasKey: !!s.llmApiKey,
    ...(s.llmLocalModelId ? { localModelId: s.llmLocalModelId } : {}),
  }
}

/**
 * Builds the local model catalog list for Settings UI, enriched with size and installation status.
 */
export function buildLocalCatalogEntries(
  catalog: Catalog,
  settings: Settings,
  modelsDir?: string,
  sha256Override?: string,
): LocalModelCatalogEntry[] {
  const llmDir = modelsDir ? join(modelsDir, 'llm') : undefined
  const activeId = settings.llmLocalModelId

  return catalog.models.map((m) => {
    const primary = m.builds[0]
    const sizeBytes = primary ? Math.round(primary.sizeGB * 1e9) : undefined
    const installed = !!(
      llmDir &&
      m.builds.some((b) => isVerified(llmDir, fileNameFor(b.url), sha256Override ?? b.sha256))
    )
    return {
      id: m.id,
      name: m.name,
      ...(sizeBytes !== undefined ? { sizeBytes } : {}),
      installed,
      active: activeId === m.id,
      ...(m.starter ? { recommended: true } : {}),
    }
  })
}

function resolveRemoteCredentials(
  input: Partial<LlmProviderInput> | undefined,
  saved: Settings,
  open: OpenFn,
): { baseUrl: string; model?: string; apiKey?: string } {
  const baseUrl = (typeof input?.baseUrl === 'string' ? input.baseUrl : saved.llmBaseUrl ?? '').trim()
  const model = (typeof input?.model === 'string' ? input.model : saved.llmRemoteModel ?? '').trim() || undefined
  let apiKey: string | undefined
  if (input?.apiKey !== undefined) {
    apiKey = typeof input.apiKey === 'string' ? input.apiKey.trim() || undefined : undefined
  } else if (saved.llmApiKey) {
    apiKey = open(saved.llmApiKey)
  }
  return { baseUrl, model, apiKey }
}

/**
 * Registers IPC handlers for LLM provider configuration and local catalog listing:
 * - `llm:get-config`
 * - `llm:set-config`
 * - `llm:test`
 * - `llm:list-remote-models`
 * - `llm:list-local-catalog`
 */
export function hookLlmProvider(deps: HookLlmProviderDeps) {
  const fetchImpl = deps.fetchImpl ?? fetch

  ipcMain.handle('llm:get-config', (): LlmProviderConfig => {
    return readLlmProviderConfig(loadSettings(deps.settingsFile))
  })

  ipcMain.handle('llm:set-config', (_e, raw: unknown): LlmProviderConfig => {
    const input = (raw && typeof raw === 'object' ? raw : {}) as Partial<LlmProviderInput>
    const kind = isLlmProviderKind(input.kind) ? input.kind : 'local'
    const current = loadSettings(deps.settingsFile)

    let nextBaseUrl = current.llmBaseUrl
    if (input.baseUrl !== undefined) {
      const trimmed = typeof input.baseUrl === 'string' ? input.baseUrl.trim() : ''
      if (!trimmed) {
        nextBaseUrl = undefined
      } else {
        const norm = normalizeBaseUrl(trimmed)
        if (!norm.ok) throw new Error(norm.error)
        nextBaseUrl = norm.url
      }
    }

    let nextRemoteModel = current.llmRemoteModel
    if (input.model !== undefined) {
      const trimmed = typeof input.model === 'string' ? input.model.trim().slice(0, 200) : ''
      nextRemoteModel = trimmed || undefined
    }

    let nextSealedKey = current.llmApiKey
    if (input.apiKey !== undefined) {
      const trimmed = typeof input.apiKey === 'string' ? input.apiKey.trim().slice(0, 1024) : ''
      if (!trimmed) {
        nextSealedKey = undefined
      } else {
        const sealed = deps.seal(trimmed)
        if (!sealed) throw new Error("Euraika-Notetaker couldn't open secure storage.")
        nextSealedKey = sealed
      }
    }

    let nextLocalModelId = current.llmLocalModelId
    if (input.localModelId !== undefined) {
      const trimmed = typeof input.localModelId === 'string' ? input.localModelId.trim() : ''
      if (!trimmed) {
        nextLocalModelId = undefined
      } else if (deps.catalog.models.some((m) => m.id === trimmed)) {
        nextLocalModelId = trimmed
      }
    }

    const updated = updateSettings(deps.settingsFile, {
      llmProvider: kind === 'local' ? undefined : kind,
      llmBaseUrl: nextBaseUrl,
      llmRemoteModel: nextRemoteModel,
      llmApiKey: nextSealedKey,
      llmLocalModelId: nextLocalModelId,
    })

    const cfg = readLlmProviderConfig(updated)
    deps.onConfigChanged?.(cfg)
    return cfg
  })

  ipcMain.handle('llm:test', async (_e, raw: unknown): Promise<LlmTestResult> => {
    const input = raw && typeof raw === 'object' ? (raw as LlmProviderInput) : undefined
    const saved = loadSettings(deps.settingsFile)
    const { baseUrl, model, apiKey } = resolveRemoteCredentials(input, saved, deps.open)
    const res = await testRemoteConnection(baseUrl, model, apiKey, fetchImpl)
    if (!res.ok) return { ok: false, error: res.error }
    return {
      ok: true,
      latencyMs: res.latencyMs,
      ...(res.model ? { model: res.model } : {}),
    }
  })

  ipcMain.handle(
    'llm:list-remote-models',
    async (_e, raw: unknown): Promise<{ ok: true; models: string[] } | { ok: false; error: string }> => {
      const input = raw && typeof raw === 'object' ? (raw as LlmProviderInput) : undefined
      const saved = loadSettings(deps.settingsFile)
      const { baseUrl, apiKey } = resolveRemoteCredentials(input, saved, deps.open)
      return listRemoteModels(baseUrl, apiKey, fetchImpl)
    },
  )

  ipcMain.handle('llm:list-local-catalog', (): LocalModelCatalogEntry[] => {
    const saved = loadSettings(deps.settingsFile)
    return buildLocalCatalogEntries(deps.catalog, saved, deps.modelsDir, deps.sha256Override)
  })
}

/**
 * Resolves the active `Llm` instance for notes/Ask based on current settings:
 * - When `llmProvider === 'openai-compat'` and `llmBaseUrl` + `llmRemoteModel` are configured,
 *   returns an OpenAI-compatible HTTP adapter.
 * - Otherwise falls back to the local llama.cpp factory.
 */
export async function createConfiguredLlm(
  settings: Settings,
  openSecret: OpenFn,
  localLlmFactory: (signal?: AbortSignal) => Promise<Llm>,
  opts?: { signal?: AbortSignal; fetchImpl?: FetchLike; contextSize?: number },
): Promise<Llm> {
  if (settings.llmProvider === 'openai-compat' && settings.llmBaseUrl?.trim() && settings.llmRemoteModel?.trim()) {
    const apiKey = settings.llmApiKey ? openSecret(settings.llmApiKey) : undefined
    return createOpenAiCompatLlm(
      {
        baseUrl: settings.llmBaseUrl,
        model: settings.llmRemoteModel,
        apiKey,
        contextSize: opts?.contextSize,
        fetchImpl: opts?.fetchImpl,
      },
      opts?.signal,
    )
  }
  return localLlmFactory(opts?.signal)
}
