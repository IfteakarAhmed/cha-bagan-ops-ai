import { roleBlock } from './perms'
import type { AgentOutcome, AgentStatus, AiAssessment, AutonomyLevel, HistoryEvent } from '../types'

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
      return 'At L0 the agent only reads and explains. It will not propose a plan.'
    case 'L1':
    case 'L2':
      return `At ${level} the agent only proposes. A person runs or approves the action. The agent acts on its own only at L3, and then only when the safety chain allows it.`
    case 'L3':
      return 'At L3 the agent may run safe, reversible actions on its own, but the safety chain still checks every action first.'
    default:
      return null
  }
}

const str = (v: unknown): string | null => (typeof v === 'string' && v.trim() ? v.trim() : null)
const obj = (v: unknown): Record<string, unknown> | null => (v && typeof v === 'object' && !Array.isArray(v) ? (v as Record<string, unknown>) : null)

export type AgentDot = 'up' | 'warn' | 'down' | 'unknown'
export interface AgentBadge {
  state: AgentDot
  label: string
  detail: string
}

/** Header AI dot. Any error from /agent/status means gray "Agent unavailable"; nothing is guessed. */
export function agentBadge(status: AgentStatus | null, error: { error: string; message: string } | null): AgentBadge {
  if (error) return { state: 'unknown', label: 'Agent unavailable', detail: `${error.error}: ${error.message}` }
  if (!status?.adapter) return { state: 'unknown', label: 'Checking agent…', detail: 'Waiting for /agent/status' }
  const a = status.adapter
  const detail = a.description ?? `adapter: ${a.in_use}`
  if (a.fallback_active || (a.configured === 'llm' && a.in_use !== 'llm'))
    return { state: 'warn', label: 'Rules fallback, no language model', detail: `Configured: ${a.configured}. ${a.fallback_reason ?? 'The language model is not answering.'}` }
  if (a.in_use === 'llm') {
    const br = a.circuit_breaker?.state
    const model = a.model ?? 'Language model'
    if (br === 'open' || br === 'half_open') return { state: 'warn', label: `${model} (breaker ${br})`, detail }
    return { state: 'up', label: model, detail }
  }
  if (a.in_use === 'fault') return { state: 'warn', label: 'Fault replay, no live model', detail }
  return { state: 'up', label: 'Rules engine, no language model', detail }
}

/** The level that applies to one incident: kill switch wins, then the latest autonomy_changed event, then the default. */
export function effectiveLevel(status: AgentStatus | null, events: HistoryEvent[]): AutonomyLevel | null {
  if (status?.autonomy.kill_switch) return 'L0'
  let latest: HistoryEvent | null = null
  for (const e of events) if (e.type === 'autonomy_changed' && (latest === null || (e.seq ?? e.id) >= (latest.seq ?? latest.id))) latest = e
  const to = obj(latest?.payload)?.to
  if (isLevel(to)) return to
  const d = status?.autonomy.default
  return isLevel(d) ? d : null
}

export const OUTCOME: Record<string, { label: string; tone: 'good' | 'warn' | 'bad' | 'info' | 'neutral' }> = {
  acted: { label: 'Acted within guardrails', tone: 'good' },
  proposed: { label: 'Proposed; a person runs it', tone: 'info' },
  held_for_human: { label: 'Held for a human', tone: 'warn' },
  refused_and_escalated: { label: 'Refused and escalated', tone: 'bad' },
  escalated: { label: 'Escalated', tone: 'warn' },
  observe_only: { label: 'Explained only (L0)', tone: 'neutral' },
  observe_only_kill_switch: { label: 'Explained only (kill switch)', tone: 'bad' },
  blocked: { label: 'Blocked', tone: 'bad' },
  plan_failed: { label: 'Plan failed', tone: 'bad' },
  stopped_budget: { label: 'Stopped: budget spent', tone: 'bad' },
  needs_review_model_disagreement: { label: 'Needs review: model and rules disagree', tone: 'warn' },
}
export const outcomeMeta = (o: AgentOutcome) => OUTCOME[o] ?? { label: o, tone: 'neutral' as const }

// ---- ai_assessment (C3) ----
export const TASK_TITLE: Record<string, string> = {
  intent_assessment: 'Intent of the change',
  failure_mode_reading: 'Failure mode in the logs',
  operator_narrative: 'Operator summary',
}

export interface Assessment {
  eventId: number
  at: string
  a: AiAssessment
}

/** The newest ai_assessment per task, in the order the tasks usually run. */
export function latestAssessments(events: HistoryEvent[]): Assessment[] {
  const byTask = new Map<string, HistoryEvent>()
  for (const e of events) {
    if (e.type !== 'ai_assessment') continue
    const t = str(obj(e.payload)?.task) ?? 'unknown'
    const cur = byTask.get(t)
    if (!cur || (e.seq ?? e.id) >= (cur.seq ?? cur.id)) byTask.set(t, e)
  }
  const order = ['intent_assessment', 'failure_mode_reading', 'operator_narrative']
  return [...byTask.entries()]
    .sort(([x], [y]) => (order.indexOf(x) + 1 || 99) - (order.indexOf(y) + 1 || 99))
    .map(([, e]) => ({ eventId: e.id, at: e.at, a: e.payload as AiAssessment }))
}

/** True when a language-model reading is missing or unusable and a person has to look (unavailable, rejected, or disagreement). */
export const needsManualReview = (a: AiAssessment) => a.manual_review === true || a.status === 'unavailable' || a.status === 'rejected'

/** Who produced the reading: the model name, or "rules fallback" when the model did not answer. */
export function readingSource(a: AiAssessment): string {
  if (a.status === 'unavailable' || a.adapter !== 'llm') return 'rules fallback'
  return a.model ?? 'language model'
}

/** Evidence/log ids the model cited, whichever field the task uses. */
export function citedIds(a: AiAssessment): string[] {
  const o = a.output
  if (!o) return []
  const ids = (o.cited_evidence_ids ?? o.cited_log_ids) as unknown
  return Array.isArray(ids) ? ids.filter((x): x is string => typeof x === 'string') : []
}

/** The model's reading as short text per task (null when there is none). */
export function readingText(a: AiAssessment): string | null {
  const o = a.output
  if (!o) return null
  if (a.task === 'intent_assessment') return str(o.reading)
  if (a.task === 'failure_mode_reading') return [str(o.failure_mode), str(o.reason)].filter(Boolean).join(': ') || null
  return null
}
export const uncertaintyNote = (a: AiAssessment): string | null => str(a.output?.uncertainty_note)

/** Statuses from which POST /incidents/{id}/agent/run is accepted (API contract: ATTRIBUTED or PLANNING). */
export const AGENT_RUNNABLE = ['ATTRIBUTED', 'PLANNING']

const STATUS_WHY: Record<string, string> = {
  DETECTED: 'the cause is not attributed yet',
  ATTRIBUTING: 'the cause is still being attributed',
  NEEDS_REVIEW: 'the incident needs a person to review the cause first',
  AWAITING_APPROVAL: 'a plan is already waiting for approval',
  EXECUTING: 'a plan is already running',
  VERIFYING: 'a plan has run and is being verified',
  RESOLVED: 'the incident is closed',
  ESCALATED: 'the incident is escalated to a person',
}

/** null if the agent may run now; otherwise the exact reason, naming the status, role or permission. */
export function agentRunBlock(status: unknown, role: string, agentError: boolean): string | null {
  const roleReason = roleBlock(role, 'agent_run')
  if (roleReason) return roleReason.replace('cannot do this', 'lacks the agent_run permission')
  if (agentError) return 'The agent is unavailable right now (GET /agent/status failed)'
  const st = typeof status === 'string' ? status.trim().toUpperCase() : ''
  if (AGENT_RUNNABLE.includes(st)) return null
  const why = STATUS_WHY[st] ?? 'the status is not one the agent runs from'
  return `The agent runs only from ${AGENT_RUNNABLE.join(' or ')}; this incident is ${st || String(status)} (${why})`
}
