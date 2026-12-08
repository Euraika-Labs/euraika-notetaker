export type ActionItem = {
  id: string
  meetingId: string
  meetingTitle: string
  startedAt: number
  text: string
  owner: string | null
  due: string | null
  done: boolean
  updatedAt: number
}

export type ActionItemFilter = {
  status?: 'all' | 'open' | 'done'
  owner?: string
  meetingId?: string
  query?: string
}

export type ParsedActionItem = {
  text: string
  owner: string | null
  due: string | null
}

const NEXT_STEPS_HEADING = /^\s*#{1,6}\s+(?:next\s+steps?|action\s+items?|follow[\s-]?ups?|tasks?|to[\s-]?dos?|actiepunten|vervolgstappen)\b/i
const ANY_HEADING = /^\s*#{1,6}\s+/
const BULLET_LINE = /^\s*(?:[-*+]|\d+[.)])\s+(?:\[[ xX]\]\s+)?(.+)$/
const CHECKBOX_LINE = /^\s*(?:[-*+]|\d+[.)])?\s*\[[ xX]\]\s+(.+)$/

function cleanInlineMarkdown(raw: string): string {
  return raw
    .replace(/\*\*(.+?)\*\*/g, '$1')
    .replace(/__(.+?)__/g, '$1')
    .replace(/`([^`]+)`/g, '$1')
    .replace(/\[([^\]]+)\]\([^)]+\)/g, '$1')
    .replace(/\s+/g, ' ')
    .trim()
}

function extractOwnerAndDue(raw: string): ParsedActionItem {
  let text = cleanInlineMarkdown(raw)
  let owner: string | null = null
  let due: string | null = null

  // Extract trailing due date forms: "(by Friday)", "(due 2026-05-01)", "— due Friday", "by May 10"
  const parenDue = text.match(/\s*\((?:due|by)\s+([^()]{2,40})\)\s*$/i)
  if (parenDue) {
    due = parenDue[1].trim()
    text = text.slice(0, parenDue.index).trim()
  } else {
    const trailingDue = text.match(/\s*(?:[-—–,]\s*)?\b(?:due|by)\s+((?:\d{4}-\d{2}-\d{2})|(?:(?:next|this)\s+\w+)|(?:(?:Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Oct|Nov|Dec)[a-z]*\s+\d{1,2}(?:,\s*\d{4})?)|(?:Mon|Tue|Wed|Thu|Fri|Sat|Sun)(?:day)?|(?:EOD|EOW|tomorrow|today))\s*\.?$/i)
    if (trailingDue) {
      due = trailingDue[1].trim()
      text = text.slice(0, trailingDue.index).trim()
    }
  }

  // Extract owner: "@Alice ...", "Alice: ...", "Alice - ...", or trailing "(Alice)" / "(@Alice)"
  const leadingMention = text.match(/^@([\p{L}\p{N}._-]{2,40})\s*[:\-—–]?\s+(.+)$/u)
  if (leadingMention) {
    owner = leadingMention[1].trim()
    text = leadingMention[2].trim()
  } else {
    const leadingName = text.match(/^([\p{Lu}][\p{L}'-]+(?:\s+[\p{Lu}][\p{L}'-]+)?)\s*[:—–]\s+(.+)$/u)
    if (leadingName) {
      owner = leadingName[1].trim()
      text = leadingName[2].trim()
    } else {
      const trailingOwner = text.match(/\s*\(@?([\p{Lu}][\p{L}'-]+(?:\s+[\p{Lu}][\p{L}'-]+)?)\)\s*$/u)
      if (trailingOwner) {
        owner = trailingOwner[1].trim()
        text = text.slice(0, trailingOwner.index).trim()
      }
    }
  }

  return { text: text.trim(), owner, due }
}

/**
 * Extracts action items from a meeting's enhanced or user Markdown notes.
 * Collects bullets under Next Steps / Action Items headings as well as any explicit Markdown checkboxes (`- [ ] ...`).
 */
export function parseNextSteps(markdown: string): ParsedActionItem[] {
  if (!markdown || !markdown.trim()) return []
  const lines = markdown.split(/\r?\n/)
  const results: ParsedActionItem[] = []
  const seen = new Set<string>()
  let inNextSteps = false

  for (const line of lines) {
    if (ANY_HEADING.test(line)) {
      inNextSteps = NEXT_STEPS_HEADING.test(line)
      continue
    }
    let match: RegExpMatchArray | null = null
    if (inNextSteps) {
      match = line.match(BULLET_LINE) ?? line.match(CHECKBOX_LINE)
    } else {
      match = line.match(CHECKBOX_LINE)
    }
    if (!match) continue
    const parsed = extractOwnerAndDue(match[1])
    if (!parsed.text) continue
    const key = parsed.text.toLowerCase()
    if (seen.has(key)) continue
    seen.add(key)
    results.push(parsed)
  }

  return results
}
