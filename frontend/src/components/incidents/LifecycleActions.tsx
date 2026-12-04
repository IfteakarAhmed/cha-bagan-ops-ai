import { useState } from 'react'
import { api, getRole, toErrorInfo, type ErrorInfo } from '../../api'
import { roleBlock } from '../../lib/perms'
import { HUMAN_SEVERITIES, type HistoryEvent, type IncidentDetail } from '../../types'
import { Badge } from '../ui/Badge'
import { Card } from '../ui/Card'
import { ErrorNote } from '../ui/ErrorNote'
import { useToast } from '../ui/Toast'
import { useCooldown } from '../../hooks/useCooldown'
import { isVerified } from '../../lib/guided'
import { effectiveStep } from './NextStepBanner'

interface Props {
  incident: IncidentDetail
  events: HistoryEvent[]
  onUpdated: () => void
}

const INPUT = 'rounded-lg border border-white/15 bg-slate-950/75 px-2.5 py-1.5 text-xs text-slate-100 placeholder:text-slate-500 focus:border-sky-400 focus:outline-none'

function ActionBtn({
  label,
  allowed,
  tooltip,
  busy,
  tone = 'neutral',
  primary = false,
  onClick,
}: {
  label: string
  allowed: boolean
  tooltip: string
  busy: boolean
  tone?: 'good' | 'warn' | 'bad' | 'info' | 'neutral'
  primary?: boolean
  onClick: () => void
}) {
  const styles = {
    good: 'border-emerald-400/40 bg-emerald-950/60 text-emerald-200 hover:bg-emerald-900/70',
    warn: 'border-amber-400/40 bg-amber-950/60 text-amber-200 hover:bg-amber-900/70',
    bad: 'border-rose-400/40 bg-rose-950/60 text-rose-200 hover:bg-rose-900/70',
    info: 'border-sky-400/40 bg-sky-950/60 text-sky-200 hover:bg-sky-900/70',
    neutral: 'border-white/15 bg-white/[0.05] text-slate-200 hover:bg-white/10',
  }
  return (
    <button
      type="button"
      disabled={!allowed || busy}
      title={allowed ? label : tooltip}
      onClick={onClick}
      className={`rounded-lg border font-medium transition-all duration-150 disabled:cursor-not-allowed disabled:opacity-35 ${
        primary
          ? 'bg-sky-500 px-5 py-2 text-sm font-semibold text-white shadow-[0_6px_20px_-6px_rgba(14,165,233,0.8)] ring-2 ring-sky-300/50 border-sky-300/60 hover:bg-sky-400'
          : `px-3 py-1.5 text-xs ${styles[tone]}`
      }`}
    >
      {label}
    </button>
  )
}

export function LifecycleActions({ incident, events, onUpdated }: Props) {
  const toast = useToast()
  const verifyCooldown = useCooldown(3000)
  const [busy, setBusy] = useState(false)
  const [reason, setReason] = useState('')
  const [budgetPct, setBudgetPct] = useState('')
  const [sevDraft, setSevDraft] = useState<string | null>(null)
  const [sevReason, setSevReason] = useState('')
  const [error, setError] = useState<ErrorInfo | null>(null)

  const st = incident.status
  const step = effectiveStep(incident, events)
  const role = getRole()
  const id = incident.incident_id
  const latestPlan = incident.plans[incident.plans.length - 1] ?? null
  const nextAction = latestPlan?.actions.find((a) => !a.executed) ?? latestPlan?.actions[0] ?? null

  // Visible = valid for the current status. Disabled = valid, but not possible for you right now (tooltip says why).
  const show = {
    approve: st === 'AWAITING_APPROVAL',
    reject: st === 'AWAITING_APPROVAL',
    execute: st === 'PLANNING' || st === 'EXECUTING',
    verify: st === 'VERIFYING',
    close: st === 'VERIFYING',
    escalate: st === 'PLANNING' || st === 'EXECUTING' || st === 'VERIFYING',
    resume: st === 'ESCALATED',
    reopen: st === 'RESOLVED',
  }
  const noPlan = latestPlan === null ? 'There is no plan yet. Propose one first' : null
  const noAction = noPlan ?? (nextAction === null ? 'The plan has no action left to execute' : null)
  const block = {
    approve: roleBlock(role, 'approve') ?? noPlan,
    reject: roleBlock(role, 'approve') ?? noPlan,
    execute: roleBlock(role, 'execute') ?? noAction,
    verify: roleBlock(role, 'verify') ?? (verifyCooldown.cooling ? 'Just requested, wait a few seconds' : null),
    close: roleBlock(role, 'close') ?? (isVerified(incident, events) ? null : 'Close needs a verified recovery. Verify first'),
    escalate: roleBlock(role, 'escalate'),
    resume: roleBlock(role, 'resume'),
    reopen: roleBlock(role, 'reopen'),
  }
  // The one button a newcomer should click now.
  const primaryKey: keyof typeof show | null =
    step === 'AWAITING_APPROVAL' ? 'approve'
    : step === 'PLANNING' ? 'execute'
    : step === 'EXECUTING' && nextAction && !nextAction.executed ? 'execute'
    : step === 'VERIFYING' ? 'verify'
    : step === 'VERIFIED' ? 'close'
    : step === 'ESCALATED' ? 'resume'
    : null
  const anyVisible = Object.values(show).some(Boolean)

  async function run(label: string, fn: () => Promise<unknown>) {
    setBusy(true)
    setError(null)
    try {
      await fn()
      toast.success(`${label} recorded.`)
      onUpdated()
    } catch (e) {
      const info = toErrorInfo(e)
      setError(info)
      toast.error(`${label} failed: ${info.message}`)
    } finally {
      setBusy(false)
    }
  }

  const noteOr = (fallback: string) => reason.trim() || fallback
  const sevValue = sevDraft ?? (HUMAN_SEVERITIES.includes(incident.severity as (typeof HUMAN_SEVERITIES)[number]) ? incident.severity : HUMAN_SEVERITIES[0])
  const sevBlock = roleBlock(role, 'patch_severity') ?? (sevReason.trim() ? null : 'Write a reason for the severity change first')

  const btn = (key: keyof typeof show, label: string, tone: 'good' | 'warn' | 'bad' | 'info' | 'neutral', onClick: () => void) =>
    show[key] && (
      <ActionBtn key={key} label={label} allowed={block[key] === null} tooltip={block[key] ?? ''} busy={busy} tone={tone} primary={primaryKey === key} onClick={onClick} />
    )

  return (
    <Card title="Actions" aside={<span className="font-mono text-xs text-slate-400" title="Incident status">status: {st}</span>}>
      <div className="space-y-4">
        {latestPlan && (
          <div className="rounded-lg border border-white/[0.07] bg-white/[0.02] p-3 text-xs">
            <div className="flex flex-wrap items-center gap-2">
              <span className="font-mono font-semibold text-sky-300">{latestPlan.plan_id}</span>
              <span className="text-slate-300">{latestPlan.summary}</span>
            </div>
            <ul className="mt-2 space-y-1">
              {latestPlan.actions.map((a) => (
                <li key={a.action_id} className="flex flex-wrap items-center gap-2 font-mono text-[11px] text-slate-300">
                  <span>{a.action_id}</span>
                  <span className="text-slate-400">{a.action} → {a.target}</span>
                  <Badge tone={a.approval.startsWith('approved') ? 'good' : a.approval.startsWith('rejected') ? 'bad' : 'warn'}>{a.approval}</Badge>
                  {a.executed && <Badge tone="info">executed</Badge>}
                </li>
              ))}
            </ul>
          </div>
        )}

        {anyVisible ? (
          <>
            <div className="flex flex-wrap items-center gap-2">
              <input
                type="text"
                value={reason}
                onChange={(e) => setReason(e.target.value)}
                placeholder="Note (optional; required when you reject): why are you doing this?"
                className={`${INPUT} min-w-[18rem] flex-1`}
              />
              {show.close && (
                <label className="flex items-center gap-1.5 text-xs text-slate-400" title="Budget % (budget_consumed_percent): share of the error budget this incident used up">
                  Error budget used by this incident (%, optional)
                  <input type="text" inputMode="decimal" value={budgetPct} onChange={(e) => setBudgetPct(e.target.value)} placeholder="auto" className={`${INPUT} w-16`} />
                </label>
              )}
            </div>

            <div className="flex flex-wrap items-center gap-2">
              {btn('approve', 'Approve', 'good', () => latestPlan && void run('Approval', () => api.approveOrReject(id, { plan_id: latestPlan.plan_id, decision: 'approve', reason: reason.trim() || undefined })))}
              {btn('reject', 'Reject', 'bad', () => latestPlan && void run('Rejection', () => api.approveOrReject(id, { plan_id: latestPlan.plan_id, decision: 'reject', reason: noteOr('Rejected by operator') })))}
              {btn('execute', 'Execute next action', 'info', () =>
                latestPlan && nextAction &&
                void run('Execution', () =>
                  api.executeAction(id, {
                    plan_id: latestPlan.plan_id,
                    action_id: nextAction.action_id,
                    action: nextAction.action,
                    target: nextAction.target,
                    idempotency_key: `${id}-${latestPlan.plan_id}-${nextAction.action_id}`,
                  }),
                ),
              )}
              {btn('verify', 'Verify recovery', 'good', () => { verifyCooldown.start(); void run('Verification', () => api.verify(id, reason.trim() ? { reason: reason.trim() } : {})) })}
              {btn('close', 'Close incident', 'good', () => void run('Closure', () => api.close(id, { recovery: noteOr('Verified recovery; closing incident'), ...(budgetPct.trim() !== '' && Number.isFinite(Number(budgetPct)) ? { budget_consumed_percent: Number(budgetPct) } : {}) })))}
              {btn('escalate', 'Escalate to a human', 'warn', () => void run('Escalation', () => api.escalate(id, { reason: noteOr('Escalated for human handling') })))}
              {btn('resume', 'Resume planning', 'info', () => void run('Resume', () => api.resume(id, { reason: noteOr('Human resumed remediation planning') })))}
              {btn('reopen', 'Reopen', 'warn', () => void run('Reopen', () => api.reopen(id, { reason: noteOr('Reopened after recurrence') })))}
            </div>
          </>
        ) : (
          <p className="text-sm text-slate-400">No action is available in status {st}. Next step is shown at the top of this page.</p>
        )}

        <div className="flex flex-wrap items-center gap-2 border-t border-white/[0.07] pt-3">
          <span className="text-xs font-medium text-slate-400">Severity</span>
          <select value={sevValue} onChange={(e) => setSevDraft(e.target.value)} className={INPUT}>
            {HUMAN_SEVERITIES.map((s) => (
              <option key={s} value={s}>
                {s}
              </option>
            ))}
          </select>
          <input
            type="text"
            value={sevReason}
            onChange={(e) => setSevReason(e.target.value)}
            placeholder="Reason for severity change (required)"
            className={`${INPUT} min-w-[14rem] flex-1`}
          />
          <ActionBtn
            label="Update severity"
            allowed={sevBlock === null}
            tooltip={sevBlock ?? ''}
            busy={busy}
            tone="neutral"
            onClick={() => void run('Severity update', () => api.patchIncident(id, { severity: sevValue, reason: sevReason.trim() }))}
          />
        </div>

        <ErrorNote error={error} />
      </div>
    </Card>
  )
}
