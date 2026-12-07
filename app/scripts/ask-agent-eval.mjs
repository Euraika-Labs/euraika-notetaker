import { existsSync } from 'node:fs'
import { spawnSync } from 'node:child_process'
import { fileURLToPath } from 'node:url'

const path = process.env.EURAIKA_NOTETAKER_ASK_MODEL
if (!path || !existsSync(path)) {
  console.error('Set EURAIKA_NOTETAKER_ASK_MODEL to an existing notes model GGUF file. Optional EURAIKA_NOTETAKER_ASK_EMBED_MODEL enables meaning search.')
  process.exit(1)
}
const result = spawnSync(process.execPath, [fileURLToPath(new URL('../../node_modules/vitest/vitest.mjs', import.meta.url)), 'run', 'test/askAgentEval.test.ts', '--reporter=verbose'], {
  cwd: fileURLToPath(new URL('../', import.meta.url)), env: { ...process.env, EURAIKA_NOTETAKER_ASK_EVAL: '1' }, stdio: 'inherit',
})
if (result.error) console.error(result.error.message)
process.exit(result.status ?? 1)
