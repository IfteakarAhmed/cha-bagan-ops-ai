import type { HistoryEvent, IncidentDetail, PlanAction } from '../types'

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

export type VerifyKind = 'verified' | 'not_recovered' | 'inconclusive' | 'pending'
export type VerifyMethod = 'measured' | 'simulated' | 'none'

export interface VerifyState {
  kind: VerifyKind
  before: Reading
  after: Reading
  method: VerifyMethod | null
  reason: string | null
}

const VERIFY_TYPES = ['recovery_verified', 'verification_failed', 'verification_inconclusive']
const key = (e: HistoryEvent) => e.seq ?? e.id
const readRate = (o: Record<string, unknown> | undefined): Reading => ({ burn: asNum(o?.burn_rate), errorRate: asNum(o?.error_rate) })

/**
 * What the platform's latest verification says about this attempt.
 * Looks at the newest of recovery_verified / verification_failed / verification_inconclusive that is NEWER than the
 * newest action_executed (a verification belongs to one attempt). Payload: status RECOVERED | NOT_RECOVERED |
 * INSUFFICIENT_DATA, method measured | simulated, before/after {error_rate, burn_rate}. Falls back to the incident's
 * verification record when there is no verification event at all (older backends, human-only verification).
 */
export function verificationState(i: IncidentDetail, events: HistoryEvent[]): VerifyState {
  const list = events.length ? events : i.history
  const executed = list.filter((e) => e.type === 'action_executed').reduce<number>((m, e) => Math.max(m, key(e)), -1)
  const all = list.filter((e) => VERIFY_TYPES.includes(e.type))
  const latest = all.filter((e) => key(e) > executed).reduce<HistoryEvent | null>((a, e) => (a === null || key(e) >= key(a) ? e : a), null)
  // numbers for a closed incident come from the last recovery_verified, even if later events exist
  const lastOk = all.filter((e) => e.type === 'recovery_verified').reduce<HistoryEvent | null>((a, e) => (a === null || key(e) >= key(a) ? e : a), null)
  const source = i.status === 'RESOLVED' ? (lastOk ?? latest) : latest

  if (source) {
    const pl = asObj(source.payload)
    const status = typeof pl?.status === 'string' ? pl.status : null
    let kind: VerifyKind
    if (status === 'NOT_RECOVERED' || source.type === 'verification_failed' || pl?.recovered === false) kind = 'not_recovered'
    else if (status === 'INSUFFICIENT_DATA' || source.type === 'verification_inconclusive') kind = 'inconclusive'
    else kind = 'verified'
    const m = pl?.method
    const before = readRate(asObj(pl?.before) ?? asObj(source.before))
    return {
      kind,
      before: before.burn === undefined && before.errorRate === undefined ? beforeReading(i) : before,
      after: readRate(asObj(pl?.after) ?? asObj(source.after)),
      method: m === 'measured' || m === 'simulated' || m === 'none' ? m : null,
      reason: typeof pl?.reason === 'string' ? pl.reason : null,
    }
  }
  if (all.length === 0 && i.verification?.recovered) {
    return { kind: 'verified', before: beforeReading(i), after: readReading(i.verification.indicator), method: isSimulated(i.verification.indicator) ? 'simulated' : null, reason: i.verification.reason }
  }
  return { kind: 'pending', before: beforeReading(i), after: {}, method: null, reason: null }
}

/** True when the incident is RESOLVED, or VERIFYING with a recovered verification for the current attempt. */
export function isVerified(i: IncidentDetail, events: HistoryEvent[]): boolean {
  if (i.status === 'RESOLVED') return true
  return i.status === 'VERIFYING' && verificationState(i, events).kind === 'verified'
}
