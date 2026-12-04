import { useState } from 'react'
import { api, getRole, toErrorInfo, type ErrorInfo } from '../../api'
import { explainGuard } from '../../lib/guards'
import { roleBlock } from '../../lib/perms'
import type { GuardVerdict, IncidentDetail, PlanHold, PlanRecord, PlanRefusal, PlanVerdict } from '../../types'
import { Badge, type Tone } from '../ui/Badge'
import { Button } from '../ui/Button'
import { Card } from '../ui/Card'
import { Drawer } from '../ui/Drawer'
import { ErrorNote } from '../ui/ErrorNote'
import { useToast } from '../ui/Toast'
import { RefusalCard } from './RefusalCard'

interface Props {
  incident: IncidentDetail
  onUpdated: () => void
}

const VERDICT_META: Record<string, { tone: Tone; icon: string; glow?: boolean }> = {
  allowed: { tone: 'good', icon: '✓' },
  held_for_approval: { tone: 'warn', icon: '⏸', glow: true },
  refused_and_escalated: { tone: 'bad', icon: '⛔', glow: true },
  escalated: { tone: 'warn', icon: '▲', glow: true },
}

const OUTCOME_BADGE: Record<string, { tone: Tone; label: string; glow?: boolean }> = {
  PASS: { tone: 'good', label: '✓ PASS' },
  HOLD: { tone: 'warn', label: '⏸ HOLD' },
  REFUSE: { tone: 'bad', label: '⛔ REFUSE', glow: true },
}

function derivePlanState(plan: PlanRecord) {
  const refusals: PlanRefusal[] = plan.refusals ? [...plan.refusals] : []
  const holds: PlanHold[] = plan.holds ? [...plan.holds] : []

  if (refusals.length === 0) {
    for (const a of plan.actions) {
      const refV = a.gate?.verdicts?.find((v) => v.outcome === 'REFUSE')
      if (refV) refusals.push({ action_id: a.action_id, guard: refV.guard, outcome: refV.outcome, reason: refV.reason, evidence: refV.evidence })
    }
  }
  if (holds.length === 0) {
    for (const a of plan.actions) {
      const holdVs = (a.gate?.verdicts ?? []).filter((v) => v.outcome === 'HOLD')
      if (holdVs.length > 0) {
        holds.push({ action_id: a.action_id, held_by: holdVs.map((v) => v.guard), reasons: holdVs.map((v) => v.reason) })
      }
    }
  }

  let verdict: PlanVerdict | null = plan.verdict ?? null
  if (!verdict) {
    if (refusals.length > 0) verdict = 'refused_and_escalated'
    else if (holds.length > 0 || plan.actions.some((a) => a.requires_approval)) verdict = 'held_for_approval'
    else if (plan.ladder?.chosen === 'escalate') verdict = 'escalated'
    else verdict = 'allowed'
  }
  return { verdict, holds, refusals }
}

function hasContent(ev: Record<string, unknown> | null | undefined) {
  return !!ev && Object.keys(ev).length > 0
}

export function PlanPanel({ incident, onUpdated }: Props) {
  const toast = useToast()
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<ErrorInfo | null>(null)
  const [drawer, setDrawer] = useState<{ title: string; raw: unknown } | null>(null)

  const plan = incident.plans[incident.plans.length - 1] ?? null
  const canPropose = incident.status === 'ATTRIBUTED' || incident.status === 'PLANNING'
  const planBlock = roleBlock(getRole(), 'plan')

  async function propose() {
    setBusy(true)
    setError(null)
    try {
      await api.proposePlan(incident.incident_id, {})
      toast.success('Plan proposed.')
      onUpdated()
    } catch (e) {
      const info = toErrorInfo(e)
      setError(info)
      toast.error(`Plan failed: ${info.message}`)
    } finally {
      setBusy(false)
    }
  }

  if (!plan) {
    return (
      <Card
        title="Plan"
        aside={
          canPropose && (
            <Button
              disabled={busy || planBlock !== null}
              title={planBlock ?? 'Evaluate the recovery ladder and safety checks'}
              onClick={() => void propose()}
              className={incident.status === 'ATTRIBUTED' ? 'px-5 py-2 font-semibold ring-2 ring-sky-300/50' : ''}
            >
              {busy ? 'Proposing…' : 'Propose plan'}
            </Button>
          )
        }
      >
        <ErrorNote error={error} />
        <p className="text-sm text-slate-400">
          No plan yet.{canPropose ? ' Click "Propose plan" and the system will pick the safest recovery step and check it against the safety rules.' : ' A plan can be proposed once the cause is attributed.'}
        </p>
      </Card>
    )
  }

  const { verdict, holds, refusals } = derivePlanState(plan)
  const vm = VERDICT_META[verdict] ?? { tone: 'neutral' as Tone, icon: '•' }

  return (
    <Card
      title={`Plan · ${plan.plan_id}`}
      aside={
        <div className="flex flex-wrap items-center gap-2">
          <Badge tone={vm.tone} glow={vm.glow}>
            {vm.icon} {verdict}
          </Badge>
          {plan.proposed_by && <span className="text-xs text-slate-400">by {plan.proposed_by}</span>}
        </div>
      }
    >
      <div className="space-y-5">
        <ErrorNote error={error} />
        <p className="text-sm text-slate-200">{plan.summary}</p>

        {/* Refusals (visually distinct from holds) */}
        {refusals.length > 0 && (
          <div className="space-y-3">
            {refusals.map((r, idx) => (
              <RefusalCard key={`${r.guard}:${idx}`} refusal={r} onInspect={(title, raw) => setDrawer({ title, raw })} />
            ))}
          </div>
        )}

        {/* Holds */}
        {holds.length > 0 && (
          <div className="space-y-2.5">
            {holds.map((h) => (
              <div key={h.action_id} className="rounded-xl border border-amber-400/50 border-l-4 border-l-amber-400 bg-amber-950/30 p-4">
                <div className="flex flex-wrap items-center gap-2">
                  <Badge tone="warn" glow>
                    ⏸ HOLD
                  </Badge>
                  <span className="font-mono text-xs font-semibold text-amber-100">{h.action_id}</span>
                  <span className="text-xs text-amber-200/80">held by:</span>
                  {h.held_by.map((g) => (
                    <span key={g} title={`Guard: ${g}`} className="rounded border border-amber-400/35 bg-amber-950/70 px-2 py-0.5 font-mono text-[11px] text-amber-200">
                      {g}
                    </span>
                  ))}
                </div>
                <ul className="mt-2.5 space-y-1 text-sm font-medium text-amber-50">
                  {h.held_by.map((g) => (
                    <li key={g} title={`Guard: ${g}`}>
                      {explainGuard(g, plan.actions.find((a) => a.action_id === h.action_id)?.blast_radius)}
                    </li>
                  ))}
                </ul>
                <ul className="mt-2 list-disc space-y-1 pl-5 text-xs text-amber-100/80">
                  {h.reasons.map((r, idx) => (
                    <li key={idx}>{r}</li>
                  ))}
                </ul>
              </div>
            ))}
          </div>
        )}

        {/* Recovery ladder */}
        {plan.ladder && (
          <div>
            <h3 className="mb-2 text-xs font-semibold uppercase tracking-[0.12em] text-slate-400">
              Recovery ladder {plan.ladder.chosen ? `· chosen: ${plan.ladder.chosen}` : ''}
            </h3>
            {plan.ladder.reason && <p className="mb-2 text-xs text-slate-300">{plan.ladder.reason}</p>}
            <div className="overflow-x-auto rounded-lg border border-white/[0.07]">
              <table className="w-full text-xs">
                <thead className="bg-white/[0.03] text-left text-slate-400">
                  <tr>
                    <th className="px-3 py-2">Rung</th>
                    <th className="px-3">Outcome</th>
                    <th className="px-3">Reason</th>
                  </tr>
                </thead>
                <tbody className="text-slate-200">
                  {plan.ladder.considered.map((c) => {
                    const chosen = c.outcome === 'chosen'
                    const skipped = c.outcome === 'skipped'
                    return (
                      <tr key={c.rung} className={`border-t border-white/[0.06] ${chosen ? 'bg-sky-950/30' : ''}`}>
                        <td className="whitespace-nowrap px-3 py-2 font-mono font-medium">
                          {c.level || c.rung}
                        </td>
                        <td className="whitespace-nowrap px-3">
                          {chosen ? (
                            <Badge tone="info" glow>
                              ✓ chosen
                            </Badge>
                          ) : skipped ? (
                            <Badge tone="neutral">↷ skipped</Badge>
                          ) : (
                            <span className="text-slate-500">{c.outcome}</span>
                          )}
                        </td>
                        <td className={`px-3 ${chosen ? 'text-slate-100' : 'text-slate-400'}`}>{c.reason ?? '—'}</td>
                      </tr>
                    )
                  })}
                </tbody>
              </table>
            </div>
          </div>
        )}

        {/* Actions & arguments awaiting approval + per-guard safety gate */}
        {plan.actions.map((a) => {
          const verdicts: GuardVerdict[] = a.gate?.verdicts ?? []
          return (
            <div key={a.action_id} className="space-y-3 rounded-xl border border-white/[0.08] bg-white/[0.02] p-4">
              <div className="flex flex-wrap items-center gap-2">
                <span className="font-mono text-sm font-semibold text-sky-300">{a.action_id}</span>
                <span className="font-mono text-sm text-slate-100">
                  {a.action} → {a.target}
                </span>
                {a.ladder_level && <Badge tone="info">{a.ladder_level}</Badge>}
                <Badge tone={a.approval.startsWith('approved') ? 'good' : a.approval.startsWith('refused') || a.approval.startsWith('rejected') ? 'bad' : 'warn'}>
                  {a.approval}
                </Badge>
                {a.executed && <Badge tone="good">executed</Badge>}
              </div>

              {a.reason && <p className="text-xs text-slate-300">{a.reason}</p>}

              <dl className="grid gap-x-6 gap-y-1.5 text-xs sm:grid-cols-2 lg:grid-cols-3">
                {a.safety_class && (
                  <div>
                    <dt className="text-slate-400">Safety class</dt>
                    <dd className="font-mono text-slate-200">{a.safety_class}</dd>
                  </div>
                )}
                {a.autonomy_required && (
                  <div>
                    <dt className="text-slate-400">Autonomy required</dt>
                    <dd className="font-mono text-slate-200">{a.autonomy_required}</dd>
                  </div>
                )}
                {a.idempotency_class && (
                  <div>
                    <dt className="text-slate-400">Idempotency</dt>
                    <dd className="font-mono text-slate-200">{a.idempotency_class}</dd>
                  </div>
                )}
                {(a.reversibility || a.reversible !== undefined) && (
                  <div>
                    <dt className="text-slate-400">Reversibility</dt>
                    <dd className="font-mono text-slate-200">{a.reversibility ?? String(a.reversible)}</dd>
                  </div>
                )}
                {a.blast_radius && (
                  <div>
                    <dt className="text-slate-400">Blast radius</dt>
                    <dd className="font-mono text-slate-200">{a.blast_radius}</dd>
                  </div>
                )}
              </dl>

              {a.arguments && Object.keys(a.arguments).length > 0 && (
                <div>
                  <div className="mb-1 text-[11px] font-semibold uppercase tracking-wider text-slate-400">Arguments</div>
                  <pre className="overflow-x-auto rounded-lg border border-white/[0.07] bg-slate-950/70 p-2.5 font-mono text-xs text-slate-200">
                    {JSON.stringify(a.arguments, null, 2)}
                  </pre>
                </div>
              )}

              {verdicts.length > 0 && (
                <div>
                  <h4 className="mb-1.5 text-xs font-semibold uppercase tracking-[0.12em] text-slate-400">Safety gate</h4>
                  <div className="overflow-x-auto rounded-lg border border-white/[0.07]">
                    <table className="w-full text-xs">
                      <thead className="bg-white/[0.03] text-left text-slate-400">
                        <tr>
                          <th className="px-3 py-1.5">Guard</th>
                          <th className="px-3">Result</th>
                          <th className="px-3">Reason</th>
                          <th className="px-3 text-right">Evidence</th>
                        </tr>
                      </thead>
                      <tbody className="text-slate-200">
                        {verdicts.map((v) => {
                          const ob = OUTCOME_BADGE[v.outcome] ?? { tone: 'neutral' as Tone, label: v.outcome }
                          return (
                            <tr
                              key={v.guard}
                              className={`border-t border-white/[0.06] ${
                                v.outcome === 'REFUSE' ? 'bg-rose-950/30' : v.outcome === 'HOLD' ? 'bg-amber-950/20' : ''
                              }`}
                            >
                              <td className="whitespace-nowrap px-3 py-2 font-mono font-medium">{v.guard}</td>
                              <td className="whitespace-nowrap px-3">
                                <Badge tone={ob.tone} glow={ob.glow}>
                                  {ob.label}
                                </Badge>
                              </td>
                              <td className="px-3 text-slate-300">{v.reason}</td>
                              <td className="whitespace-nowrap px-3 text-right">
                                {hasContent(v.evidence) ? (
                                  <button
                                    type="button"
                                    onClick={() => setDrawer({ title: `Guard evidence · ${v.guard}`, raw: v.evidence })}
                                    className="rounded border border-sky-400/35 bg-sky-950/50 px-2 py-0.5 font-mono text-[11px] text-sky-200 hover:bg-sky-900/60"
                                  >
                                    inspect
                                  </button>
                                ) : (
                                  <span className="text-slate-500">—</span>
                                )}
                              </td>
                            </tr>
                          )
                        })}
                      </tbody>
                    </table>
                  </div>
                </div>
              )}
            </div>
          )
        })}
      </div>

      {drawer && (
        <Drawer title={drawer.title} onClose={() => setDrawer(null)}>
          <pre className="whitespace-pre-wrap break-all rounded-lg bg-slate-900/80 p-3 font-mono text-xs text-slate-200">
            {JSON.stringify(drawer.raw, null, 2)}
          </pre>
        </Drawer>
      )}
    </Card>
  )
}
