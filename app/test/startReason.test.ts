import { readFileSync } from 'node:fs'
import { join } from 'node:path'
import { describe, expect, it } from 'vitest'
import { AI_APP_ARG, startArgs, startReason } from '../src/main/startReason'

const env = {}

describe('why Euraika-Notetaker started (#147)', () => {
  it('is an AI app when its euraika-notetaker-mcp says so', () => {
    expect(startReason({ argv: ['Euraika-Notetaker.exe', '--hidden', AI_APP_ARG], env })).toBe('ai-app')
    expect(startReason({ argv: ['Euraika-Notetaker'], env: { EURAIKA_NOTETAKER_STARTED_BY: 'ai-app' } })).toBe('ai-app')
  })
  it('is an AI app when an older euraika-notetaker-mcp started it with only --hidden (Linux can see the parent)', () => {
    expect(startReason({ argv: ['euraika-notetaker', '--hidden'], env, parent: 'euraika-notetaker-mcp' })).toBe('ai-app')
    expect(startReason({ argv: ['Euraika-Notetaker.exe', '--hidden'], env, parent: 'euraika-notetaker-mcp.exe' })).toBe('ai-app')
  })
  it('is login for the login item (--hidden on Windows and Linux, the Mac says so itself)', () => {
    expect(startReason({ argv: ['Euraika-Notetaker.exe', '--hidden'], env })).toBe('login')
    expect(startReason({ argv: ['Euraika-Notetaker'], env, openedAtLogin: true })).toBe('login')
    expect(startReason({ argv: ['euraika-notetaker', '--hidden'], env, parent: 'systemd' })).toBe('login')
  })
  it('is an update when the installer opens it again', () => {
    expect(startReason({ argv: ['Euraika-Notetaker.exe', '--updated'], env })).toBe('update')
  })
  it('is the person otherwise (a shortcut, the Start menu, a notification clicked after quitting)', () => {
    expect(startReason({ argv: ['Euraika-Notetaker.exe'], env })).toBe('user')
    expect(startReason({ argv: ['Euraika-Notetaker.exe', '--allow-file-access-from-files'], env })).toBe('user')
  })
  it('logs the switches it was given, never a path', () => {
    expect(startArgs(['C:\\Users\\sam\\AppData\\Local\\Programs\\euraika-notetaker\\Euraika-Notetaker.exe', '--hidden', AI_APP_ARG, 'C:\\Users\\sam\\file.txt', '--x=/home/sam/a'])).toBe(`--hidden ${AI_APP_ARG} --x`)
    expect(startArgs(['Euraika-Notetaker'])).toBe('none')
  })
  it('is what both euraika-notetaker-mcp helpers pass when they start Euraika-Notetaker', () => {
    for (const f of ['native/euraika-notetaker-mcp-relay/src/main.rs', 'native/euraika-notetaker-mcp/main.swift']) expect(readFileSync(join(__dirname, '..', f), 'utf8')).toContain(`"${AI_APP_ARG}"`)
  })
})
