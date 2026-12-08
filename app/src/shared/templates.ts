export type SummaryTemplate = {
  id: string
  name: string
  prompt: string
  builtIn?: boolean
  createdAt: number
}

export const BUILT_IN_TEMPLATES: readonly SummaryTemplate[] = [
  {
    id: 'default',
    name: 'Default',
    prompt: 'Write clear, well-structured meeting notes with key discussion points, decisions made, and concrete next steps with owners when mentioned.',
    builtIn: true,
    createdAt: 0,
  },
  {
    id: 'one-on-one',
    name: '1:1',
    prompt: 'Summarize this 1:1 conversation into sections: Check-in & Updates, Feedback & Coaching, Blockers & Support Needed, and Next Steps with owners.',
    builtIn: true,
    createdAt: 0,
  },
  {
    id: 'sales',
    name: 'Sales Call',
    prompt: 'Summarize this sales call into sections: Prospect Context & Pain Points, Requirements & Objections, Budget & Timeline, and Next Steps with owners.',
    builtIn: true,
    createdAt: 0,
  },
  {
    id: 'standup',
    name: 'Standup',
    prompt: 'Write a concise standup summary grouped by person or topic: Completed, Up Next, and Blockers. Keep bullets short and scannable.',
    builtIn: true,
    createdAt: 0,
  },
  {
    id: 'executive',
    name: 'Executive Brief',
    prompt: 'Write a brief executive summary: 2-3 sentence TL;DR, Key Decisions, Risks & Open Questions, and Next Steps with owners and dates.',
    builtIn: true,
    createdAt: 0,
  },
  {
    id: 'detailed',
    name: 'Detailed Notes',
    prompt: 'Write comprehensive meeting notes preserving technical details, reasoning behind decisions, trade-offs discussed, open questions, and full Next Steps.',
    builtIn: true,
    createdAt: 0,
  },
] as const

export const isBuiltInTemplateId = (id: string): boolean => BUILT_IN_TEMPLATES.some((t) => t.id === id)
export const builtInTemplate = (id: string): SummaryTemplate | undefined => BUILT_IN_TEMPLATES.find((t) => t.id === id)
