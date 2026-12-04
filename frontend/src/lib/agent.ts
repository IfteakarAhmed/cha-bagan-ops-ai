import type { AgentStatus, AutonomyLevel } from '../types'

export const AUTONOMY: { level: AutonomyLevel; name: string; meaning: string }[] = [
  { level: 'L0', name: 'Observe', meaning: 'Reads telemetry and explains. Proposes and does nothing.' },
  { level: 'L1', name: 'Suggest', meaning: 'Proposes plans. A person confirms and runs every one.' },
  { level: 'L2', name: 'Act with approval', meaning: 'Runs an action only after a named person approves that exact action.' },
  { level: 'L3', name: 'Act within guardrails', meaning: 'Runs safe, reversible, allowlisted actions on its own, then reports.' },
]

export const isLevel = (v: unknown): v is AutonomyLevel => v === 'L0' || v === 'L1' || v === 'L2' || v === 'L3'

/** One sentence on what the agent will actually do at this level (shown next to the Run button). */
export function autonomyNote(level: AutonomyLevel | null): string | null {
  switch (level) {
    case 'L0':
      return 'At L0 the agent can only read and explain, so it cannot propose a plan. Raise the level to L1 or higher.'
    case 'L1':
    case 'L2':
      return `At ${level} the agent only proposes. A person runs or approves the action. The agent acts on its own only at L3, and then only when the safety chain allows it.`
    case 'L3':
      return 'At L3 the agent may run safe, reversible actions on its own, but the safety chain still checks every action first.'
    default:
      return null
  }
}

export type AgentDot = 'up' | 'warn' | 'down' | 'unknown'
export interface AgentBadge {
  state: AgentDot
  label: string
  detail: string
}

const str = (v: unknown): string | null => (typeof v === 'string' && v.trim() ? v.trim() : null)

/** The honest label for what is reasoning. Uses the label the backend returns; otherwise derives it from adapter / model. */
export function agentLabel(s: AgentStatus): string {
  const given = str(s.label)
  if (given) return given
  const adapter = str(s.adapter)?.toLowerCase()
  if (adapter === 'rules') return 'Rules engine, no language model'
  if (adapter === 'llm') return str(s.model) ?? 'Language model'
  if (adapter === 'fault') return 'Fault replay, no live model'
  return adapter ?? 'Agent'
}

/** Header AI dot. Any error from /agent/status means gray "Agent unavailable"; nothing is guessed. */
export function agentBadge(status: AgentStatus | null, error: { error: string; message: string } | null): AgentBadge {
  if (error) return { state: 'unknown', label: 'Agent unavailable', detail: `${error.error}: ${error.message}` }
  if (!status) return { state: 'unknown', label: 'Checking agent…', detail: 'Waiting for /agent/status' }
  const label = agentLabel(status)
  const breaker = str(status.breaker)?.toLowerCase()
  const err = str(status.last_error)
  if (breaker === 'open' || breaker === 'half_open')
    return { state: 'warn', label: `${label} (model down, using fallback)`, detail: `Circuit breaker ${breaker}${err ? `. Last error: ${err}` : ''}` }
  if (err) return { state: 'warn', label, detail: `Last error: ${err}` }
  return { state: 'up', label, detail: `adapter: ${str(status.adapter) ?? 'not reported'}${str(status.model) ? ` · model: ${status.model}` : ''}` }
}
