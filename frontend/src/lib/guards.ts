// Plain-English meaning of each safety guard (core/safety chain order). Raw guard name stays visible as a tooltip.
const MEANING: Record<string, (ctx: { blast?: string | null }) => string> = {
  human_recency: () => 'because a person changed this recently, so the system waits instead of overriding them',
  emergency: () => 'because an emergency or freeze is active',
  self_heal_owner: () => 'because another automatic process already owns this fix',
  sync_window: () => 'because the system is inside a sync window where changes are not allowed',
  idempotency: () => 'because this exact action was already requested',
  blast_radius: ({ blast }) => `because this change would touch ${blast ? blast : 'more than the allowed number of services'}`,
  autonomy_level: () => 'because the agent is not allowed to do this on its own at its current autonomy level',
  approval: () => 'because a human has to approve this action first',
}

const norm = (g: string) => g.toLowerCase().replace(/[^a-z0-9]+/g, '_').replace(/^_|_$/g, '')

export function explainGuard(guard: string, blast?: string | null): string {
  const m = MEANING[norm(guard)]
  return m ? `Held ${m({ blast })}.` : 'Held by this safety guard until a human decides.'
}

export interface GuardReason {
  guard: string
  reason: string
}

/**
 * The guards that put a plan on hold, each with its own reason, for the "Needs human approval because ..." banner.
 * Prefers the per-guard gate verdicts of the actions (guard and reason always belong together); falls back to the
 * plan's holds[] where held_by[i] pairs with reasons[i].
 */
export function holdReasons(plan: {
  actions: { gate?: { verdicts?: { guard: string; outcome: string; reason: string }[] } | null }[]
  holds?: { held_by: string[]; reasons: string[] }[]
}): GuardReason[] {
  const out: GuardReason[] = []
  for (const a of plan.actions) {
    for (const v of a.gate?.verdicts ?? []) if (v.outcome === 'HOLD') out.push({ guard: v.guard, reason: v.reason })
  }
  if (out.length > 0) return out
  for (const h of plan.holds ?? []) h.held_by.forEach((g, i) => out.push({ guard: g, reason: h.reasons[i] ?? explainGuard(g) }))
  return out
}
