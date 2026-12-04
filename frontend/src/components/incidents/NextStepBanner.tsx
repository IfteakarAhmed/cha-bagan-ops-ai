import { isVerified } from '../../lib/guided'
import type { HistoryEvent, IncidentDetail } from '../../types'

const STEPS: Record<string, string> = {
  ATTRIBUTED: 'Review the cause, then click Propose plan',
  AWAITING_APPROVAL: 'A human must approve. Read why it is held, then Approve or Reject',
  EXECUTING: 'Action queued, the worker is applying it. This page refreshes itself',
  VERIFYING: 'Check recovery, then Verify or Escalate',
  VERIFIED: 'Close the incident',
  // neutral hints for the other states
  DETECTED: 'The incident was just detected. Attribution is starting',
  ATTRIBUTING: 'The system is working out the cause. This page refreshes itself',
  NEEDS_REVIEW: 'The system could not decide on its own. Review the evidence below',
  PLANNING: 'A plan exists. Execute its next action, or escalate if it looks wrong',
  ESCALATED: 'Handed to a human. Click Resume when planning can continue',
  RESOLVED: 'Done. Reopen only if the problem comes back',
}

/** The step to take next, as a status string (VERIFYING with a passed verification counts as VERIFIED). */
export function effectiveStep(i: IncidentDetail, events: HistoryEvent[]): string {
  return i.status === 'VERIFYING' && isVerified(i, events) ? 'VERIFIED' : i.status
}

export function NextStepBanner({ incident, events }: { incident: IncidentDetail; events: HistoryEvent[] }) {
  const step = effectiveStep(incident, events)
  let text = STEPS[step] ?? `Status: ${step}`
  const waiting = incident.status === 'EXECUTING'
  const unexecuted = incident.plans[incident.plans.length - 1]?.actions.some((a) => !a.executed)
  if (waiting && unexecuted) text += '. If nothing is queued yet, click Execute'
  return (
    <div className="flex items-center gap-3 rounded-xl border border-sky-400/40 bg-sky-950/50 px-5 py-3 shadow-[0_0_24px_-12px_rgba(56,189,248,0.7)]" role="status">
      <span className="rounded bg-sky-500/20 px-2 py-0.5 text-[11px] font-semibold uppercase tracking-wider text-sky-200">Next step</span>
      <span className="text-sm font-medium text-sky-50">{text}</span>
      {waiting && <span className="ml-auto h-2 w-2 animate-pulse rounded-full bg-sky-300" title="Refreshing automatically" />}
    </div>
  )
}
