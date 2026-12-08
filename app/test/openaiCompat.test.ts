import { afterEach, describe, expect, it } from 'vitest'
import { createServer, type IncomingMessage, type Server, type ServerResponse } from 'node:http'
import type { AddressInfo } from 'node:net'
import {
  createOpenAiCompatLlm,
  endpointUrl,
  listRemoteModels,
  normalizeBaseUrl,
  ollamaTagsUrl,
  testRemoteConnection,
} from '../src/main/llm/openaiCompat'
import { createConfiguredLlm, readLlmProviderConfig } from '../src/main/llm/ipc'
import type { Llm } from '../src/main/notes/enhance'

const servers: Server[] = []

async function startMockServer(handler: (req: IncomingMessage, res: ServerResponse) => void): Promise<string> {
  const server = createServer(handler)
  servers.push(server)
  await new Promise<void>((resolve) => server.listen(0, '127.0.0.1', () => resolve()))
  const { port } = server.address() as AddressInfo
  return `http://127.0.0.1:${port}`
}

async function readBody(req: IncomingMessage): Promise<string> {
  const chunks: Buffer[] = []
  for await (const chunk of req) chunks.push(Buffer.from(chunk))
  return Buffer.concat(chunks).toString('utf8')
}

afterEach(async () => {
  await Promise.all(
    servers.splice(0).map((s) => new Promise<void>((resolve) => s.close(() => resolve()))),
  )
})

describe('normalizeBaseUrl & endpoint resolution', () => {
  it('accepts http and https URLs and strips trailing slashes', () => {
    expect(normalizeBaseUrl('http://localhost:11434/v1/')).toEqual({ ok: true, url: 'http://localhost:11434/v1' })
    expect(normalizeBaseUrl('https://llm.internal:8443///')).toEqual({ ok: true, url: 'https://llm.internal:8443' })
  })

  it('rejects non-http schemes, malformed URLs, and embedded credentials', () => {
    expect(normalizeBaseUrl('').ok).toBe(false)
    expect(normalizeBaseUrl('not a url').ok).toBe(false)
    expect(normalizeBaseUrl('file:///etc/passwd').ok).toBe(false)
    expect(normalizeBaseUrl('ftp://example.com').ok).toBe(false)
    expect(normalizeBaseUrl('http://user:pass@localhost:11434').ok).toBe(false)
  })

  it('does not duplicate /v1 when building endpoints', () => {
    expect(endpointUrl('http://localhost:11434', '/chat/completions')).toBe('http://localhost:11434/v1/chat/completions')
    expect(endpointUrl('http://localhost:11434/v1', '/chat/completions')).toBe('http://localhost:11434/v1/chat/completions')
    expect(ollamaTagsUrl('http://localhost:11434/v1')).toBe('http://localhost:11434/api/tags')
    expect(ollamaTagsUrl('http://localhost:11434')).toBe('http://localhost:11434/api/tags')
  })
})

describe('createOpenAiCompatLlm', () => {
  it('streams SSE chat completions, sends Authorization header and history, and accumulates tokens', async () => {
    let seenAuth: string | undefined
    let seenBody: Record<string, unknown> | undefined

    const base = await startMockServer(async (req, res) => {
      if (req.url === '/v1/chat/completions' && req.method === 'POST') {
        seenAuth = req.headers.authorization
        seenBody = JSON.parse(await readBody(req))
        res.writeHead(200, { 'Content-Type': 'text/event-stream' })
        res.write('data: {"choices":[{"delta":{"content":"## Summary\\n"}}]}\n\n')
        res.write(': keep-alive comment\n\n')
        res.write('data: {"choices":[{"delta":{"content":"- Shipped "}}]}\n\n')
        res.write('data: {"choices":[{"delta":{"content":"v2"}}]}\n\n')
        res.write('data: [DONE]\n\n')
        res.end()
        return
      }
      res.writeHead(404)
      res.end()
    })

    const llm = createOpenAiCompatLlm({
      baseUrl: `${base}/v1`,
      model: 'llama3.2',
      apiKey: 'secret-token-123',
      contextSize: 16384,
    })

    expect(llm.contextSize).toBe(16384)
    expect(await llm.count(['hello world', ''])).toEqual([3, 0])

    const tokens: string[] = []
    const text = await llm.chat('Write the next steps', (tok) => tokens.push(tok), {
      maxTokens: 500,
      temperature: 0.2,
      before: ['Earlier prompt', 'Earlier answer'],
    })

    expect(text).toBe('## Summary\n- Shipped v2')
    expect(tokens).toEqual(['## Summary\n', '- Shipped ', 'v2'])
    expect(seenAuth).toBe('Bearer secret-token-123')
    expect(seenBody).toMatchObject({
      model: 'llama3.2',
      stream: true,
      max_tokens: 500,
      temperature: 0.2,
      messages: [
        { role: 'user', content: 'Earlier prompt' },
        { role: 'assistant', content: 'Earlier answer' },
        { role: 'user', content: 'Write the next steps' },
      ],
    })
  })

  it('supports non-streaming JSON fallback responses', async () => {
    const base = await startMockServer((req, res) => {
      if (req.url === '/v1/chat/completions') {
        res.writeHead(200, { 'Content-Type': 'application/json' })
        res.end(JSON.stringify({ choices: [{ message: { content: 'Plain JSON answer' } }] }))
        return
      }
      res.writeHead(404)
      res.end()
    })

    const llm = createOpenAiCompatLlm({ baseUrl: base, model: 'qwen2.5' })
    const chunks: string[] = []
    const out = await llm.chat('Hi', (t) => chunks.push(t))
    expect(out).toBe('Plain JSON answer')
    expect(chunks).toEqual(['Plain JSON answer'])
  })

  it('surfaces HTTP errors cleanly and honors AbortSignal', async () => {
    const base = await startMockServer((req, res) => {
      if (req.url === '/v1/chat/completions') {
        res.writeHead(401, { 'Content-Type': 'application/json' })
        res.end(JSON.stringify({ error: 'invalid api key' }))
        return
      }
      res.writeHead(404)
      res.end()
    })

    const llm = createOpenAiCompatLlm({ baseUrl: base, model: 'gpt-4o-mini' })
    await expect(llm.chat('Hello', () => {})).rejects.toThrow(/HTTP 401/)

    const ac = new AbortController()
    ac.abort(new Error('user stopped'))
    const abortedLlm = createOpenAiCompatLlm({ baseUrl: base, model: 'gpt-4o-mini' }, ac.signal)
    await expect(abortedLlm.chat('Hello', () => {})).rejects.toThrow(/user stopped/)
  })
})

describe('listRemoteModels & testRemoteConnection', () => {
  it('lists models from /v1/models with optional Bearer auth', async () => {
    let seenAuth: string | undefined
    const base = await startMockServer((req, res) => {
      if (req.url === '/v1/models') {
        seenAuth = req.headers.authorization
        res.writeHead(200, { 'Content-Type': 'application/json' })
        res.end(JSON.stringify({ data: [{ id: 'llama3.2' }, { id: 'mistral:7b' }] }))
        return
      }
      res.writeHead(404)
      res.end()
    })

    const listed = await listRemoteModels(`${base}/v1`, 'tok-abc')
    expect(listed).toEqual({ ok: true, models: ['llama3.2', 'mistral:7b'] })
    expect(seenAuth).toBe('Bearer tok-abc')

    const tested = await testRemoteConnection(base, 'llama3.2', 'tok-abc')
    expect(tested.ok).toBe(true)
    if (tested.ok) {
      expect(tested.models).toEqual(['llama3.2', 'mistral:7b'])
      expect(tested.model).toBe('llama3.2')
      expect(tested.latencyMs).toBeGreaterThanOrEqual(0)
    }

    const missingModel = await testRemoteConnection(base, 'nonexistent-model', 'tok-abc')
    expect(missingModel.ok).toBe(false)
    if (!missingModel.ok) expect(missingModel.error).toMatch(/not found/)
  })

  it('falls back to Ollama /api/tags when /v1/models returns 404', async () => {
    const base = await startMockServer((req, res) => {
      if (req.url === '/api/tags') {
        res.writeHead(200, { 'Content-Type': 'application/json' })
        res.end(JSON.stringify({ models: [{ name: 'gemma3:4b' }, { name: 'qwen3:8b' }] }))
        return
      }
      res.writeHead(404)
      res.end()
    })

    const listed = await listRemoteModels(`${base}/v1`)
    expect(listed).toEqual({ ok: true, models: ['gemma3:4b', 'qwen3:8b'] })

    const tested = await testRemoteConnection(`${base}/v1`, 'gemma3:4b')
    expect(tested.ok).toBe(true)
    if (tested.ok) expect(tested.models).toEqual(['gemma3:4b', 'qwen3:8b'])
  })

  it('returns an error when the server is unreachable or returns HTTP 500', async () => {
    const base = await startMockServer((_req, res) => {
      res.writeHead(500)
      res.end('Internal error')
    })

    const res = await testRemoteConnection(base)
    expect(res.ok).toBe(false)
    if (!res.ok) expect(res.error).toMatch(/HTTP 500/)
  })
})

describe('createConfiguredLlm & readLlmProviderConfig', () => {
  it('uses local fallback when provider is local or incomplete, and switches to remote when configured', async () => {
    const localLlm: Llm = {
      contextSize: 8192,
      count: async (texts) => texts.map((s) => s.length),
      chat: async () => 'from-local',
    }
    const localFactory = async () => localLlm

    const fallback = await createConfiguredLlm({}, () => undefined, localFactory)
    expect(await fallback.chat('hi', () => {})).toBe('from-local')

    const base = await startMockServer((req, res) => {
      if (req.url === '/v1/chat/completions') {
        res.writeHead(200, { 'Content-Type': 'text/event-stream' })
        res.write('data: {"choices":[{"delta":{"content":"from-remote"}}]}\n\n')
        res.write('data: [DONE]\n\n')
        res.end()
        return
      }
      res.writeHead(404)
      res.end()
    })

    const settings = {
      llmProvider: 'openai-compat' as const,
      llmBaseUrl: `${base}/v1`,
      llmRemoteModel: 'llama3.2',
      llmApiKey: 'sealed-cipher',
    }
    const safeCfg = readLlmProviderConfig(settings)
    expect(safeCfg).toEqual({
      kind: 'openai-compat',
      baseUrl: `${base}/v1`,
      model: 'llama3.2',
      hasKey: true,
    })
    expect('apiKey' in safeCfg).toBe(false)

    const remote = await createConfiguredLlm(settings, (c) => (c === 'sealed-cipher' ? 'real-key' : undefined), localFactory)
    expect(await remote.chat('hi', () => {})).toBe('from-remote')
  })
})
