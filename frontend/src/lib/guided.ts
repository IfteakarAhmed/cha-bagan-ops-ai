import type { IncidentDetail, PlanAction } from '../types'

export const STEPS = ['Found', 'Cause', 'Plan', 'Approve', 'Fix', 'Verified'] as const

/** Index of the current step (0..5) and whether every step is done. Derived from status + verification record. */
export function stepOf(i: IncidentDetail): { index: number; allDone: boolean } {
  switch (i.status) {
    case 'ATTRIBUTED':
      return { index: 1, allDone: false }
    case 'PLANNING':
    case 'ESCALATED':
      return { index: 2, allDone: false }
    case 'AWAITING_APPROVAL':
      return { index: 3, allDone: false }
    case 'EXECUTING':
      return { index: 4, allDone: false }
    case 'VERIFYING':
      return { index: 5, allDone: false }
    case 'RESOLVED':
      return { index: 5, allDone: true }
    default: // DETECTED, ATTRIBUTING, NEEDS_REVIEW
      return { index: 0, allDone: false }
  }
}

export const latestPlan = (i: IncidentDetail) => i.plans[i.plans.length - 1] ?? null
export const nextAction = (i: IncidentDetail): PlanAction | null => {
  const p = latestPlan(i)
  return p?.actions.find((a) => !a.executed) ?? null
}

const asNum = (v: unknown): number | undefined => (typeof v === 'number' && Number.isFinite(v) ? v : undefined)
const asObj = (v: unknown): Record<string, unknown> | undefined => (v && typeof v === 'object' ? (v as Record<string, unknown>) : undefined)

export interface Reading {
  burn?: number
  errorRate?: number
}

/** Reads burn rate / error rate from a loosely typed indicator object (flat, or nested under after/user_visible). */
export function readReading(ind: Record<string, unknown> | null | undefined): Reading {
  const o = asObj(ind)
  if (!o) return {}
  const src = asObj(o.after) ?? asObj(o.user_visible) ?? o
  return { burn: asNum(src.burn_rate), errorRate: asNum(src.error_rate) }
}

export function isSimulated(ind: Record<string, unknown> | null | undefined): boolean {
  const o = asObj(ind)
  if (!o) return false
  const src = asObj(o.after) ?? o
  return o.method === 'simulated' || src.method === 'simulated' || o.simulated === true
}

/** "Before" = the indicator the incident was opened with (the failing window). */
export function beforeReading(i: IncidentDetail): Reading {
  const s = i.indicator?.services?.find((x) => x.service === i.service && x.indicator) ?? i.indicator?.services?.find((x) => x.indicator)
  const uv = s?.indicator?.user_visible
  return { burn: uv?.burn_rate, errorRate: uv?.error_rate }
}
