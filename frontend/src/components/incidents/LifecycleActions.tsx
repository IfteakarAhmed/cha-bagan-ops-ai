import { useState } from 'react'
import { api, toErrorInfo, type ErrorInfo } from '../../api'
import { HUMAN_SEVERITIES, type IncidentDetail } from '../../types'
import { Badge } from '../ui/Badge'
import { Card } from '../ui/Card'
import { ErrorNote } from '../ui/ErrorNote'

interface Props {
  incident: IncidentDetail
  onUpdated: () => void
}

const INPUT = 'rounded-lg border border-white/15 bg-slate-950/75 px-2.5 py-1.5 text-xs text-slate-100 placeholder:text-slate-500 focus:border-sky-400 focus:outline-none'

function ActionBtn({
  label,
  allowed,
  tooltip,
  busy,
  tone = 'neutral',
  onClick,
}: {
  label: string
  allowed: boolean
  tooltip: string
  busy: boolean
  tone?: 'good' | 'warn' | 'bad' | 'info' | 'neutral'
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
      className={`rounded-lg border px-3 py-1.5 text-xs font-medium transition-all duration-150 disabled:cursor-not-allowed disabled:opacity-35 ${styles[tone]}`}
    >
      {label}
    </button>
  )
}

export function LifecycleActions({ incident, onUpdated }: Props) {
  const [busy, setBusy] = useState(false)
  const [reason, setReason] = useState('')
  const [budgetPct, setBudgetPct] = useState('1.6')
  const [sevDraft, setSevDraft] = useState<string | null>(null)
  const [sevReason, setSevReason] = useState('')
  const [error, setError] = useState<ErrorInfo | null>(null)
  const [notice, setNotice] = useState<string | null>(null)

  const st = incident.status
  const id = incident.incident_id
  const latestPlan = incident.plans[incident.plans.length - 1] ?? null
  const nextAction = latestPlan?.actions.find((a) => !a.executed) ?? latestPlan?.actions[0] ?? null

  const canApprove = st === 'AWAITING_APPROVAL' && latestPlan !== null
  const canReject = st === 'AWAITING_APPROVAL' && latestPlan !== null
  const canExecute = (st === 'PLANNING' || st === 'EXECUTING') && latestPlan !== null && nextAction !== null
  const canVerify = st === 'VERIFYING'
  const canClose = st === 'VERIFYING'
  const canEscalate = st === 'PLANNING' || st === 'EXECUTING' || st === 'VERIFYING'
  const canResume = st === 'ESCALATED'
  const canReopen = st === 'RESOLVED'

  async function run(label: string, fn: () => Promise<unknown>) {
    setBusy(true)
    setError(null)
    setNotice(null)
    try {
      await fn()
      setNotice(`${label} recorded.`)
      onUpdated()
    } catch (e) {
      setError(toErrorInfo(e))
    } finally {
      setBusy(false)
    }
  }

  const noteOr = (fallback: string) => reason.trim() || fallback
  const sevValue = sevDraft ?? (HUMAN_SEVERITIES.includes(incident.severity as (typeof HUMAN_SEVERITIES)[number]) ? incident.severity : HUMAN_SEVERITIES[0])

  return (
    <Card title="Lifecycle & severity actions" aside={<span className="font-mono text-xs text-slate-400">status: {st}</span>}>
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

        <div className="flex flex-wrap items-center gap-2">
          <input
            type="text"
            value={reason}
            onChange={(e) => setReason(e.target.value)}
            placeholder="Reason / recovery note (used by reject, verify, close, escalate, resume, reopen)"
            className={`${INPUT} min-w-[18rem] flex-1`}
          />
          <label className="flex items-center gap-1.5 text-xs text-slate-400">
            Budget %
            <input type="text" inputMode="decimal" value={budgetPct} onChange={(e) => setBudgetPct(e.target.value)} className={`${INPUT} w-16`} />
          </label>
        </div>

        <div className="flex flex-wrap gap-2">
          <ActionBtn
            label="Approve"
            allowed={canApprove}
            tooltip="Allowed only in AWAITING_APPROVAL when a plan is pending"
            busy={busy}
            tone="good"
            onClick={() => latestPlan && void run('Approval', () => api.approveOrReject(id, { plan_id: latestPlan.plan_id, decision: 'approve', reason: reason.trim() || undefined }))}
          />
          <ActionBtn
            label="Reject"
            allowed={canReject}
            tooltip="Allowed only in AWAITING_APPROVAL when a plan is pending"
            busy={busy}
            tone="bad"
            onClick={() => latestPlan && void run('Rejection', () => api.approveOrReject(id, { plan_id: latestPlan.plan_id, decision: 'reject', reason: noteOr('Rejected by operator') }))}
          />
          <ActionBtn
            label="Execute"
            allowed={canExecute}
            tooltip="Allowed only in PLANNING or EXECUTING when a plan action is ready"
            busy={busy}
            tone="info"
            onClick={() =>
              latestPlan &&
              nextAction &&
              void run('Execution', () =>
                api.executeAction(id, {
                  plan_id: latestPlan.plan_id,
                  action_id: nextAction.action_id,
                  action: nextAction.action,
                  target: nextAction.target,
                  idempotency_key: `${id}-${latestPlan.plan_id}-${nextAction.action_id}`,
                }),
              )
            }
          />
          <ActionBtn
            label="Verify"
            allowed={canVerify}
            tooltip="Allowed only in VERIFYING"
            busy={busy}
            tone="good"
            onClick={() => void run('Verification', () => api.verify(id, { recovered: true, reason: noteOr('Indicator recovered within objective') }))}
          />
          <ActionBtn
            label="Close"
            allowed={canClose}
            tooltip="Allowed only in VERIFYING (requires a recorded verification)"
            busy={busy}
            tone="good"
            onClick={() => void run('Closure', () => api.close(id, { recovery: noteOr('Verified recovery; closing incident'), budget_consumed_percent: Number(budgetPct) || 0 }))}
          />
          <ActionBtn
            label="Escalate"
            allowed={canEscalate}
            tooltip="Allowed only in PLANNING, EXECUTING, or VERIFYING"
            busy={busy}
            tone="warn"
            onClick={() => void run('Escalation', () => api.escalate(id, { reason: noteOr('Escalated for human handling') }))}
          />
          <ActionBtn
            label="Resume"
            allowed={canResume}
            tooltip="Allowed only in ESCALATED"
            busy={busy}
            tone="info"
            onClick={() => void run('Resume', () => api.resume(id, { reason: noteOr('Human resumed remediation planning') }))}
          />
          <ActionBtn
            label="Reopen"
            allowed={canReopen}
            tooltip="Allowed only in RESOLVED"
            busy={busy}
            tone="warn"
            onClick={() => void run('Reopen', () => api.reopen(id, { reason: noteOr('Reopened after recurrence') }))}
          />
        </div>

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
            allowed={true}
            tooltip=""
            busy={busy}
            tone="neutral"
            onClick={() => void run('Severity update', () => api.patchIncident(id, { severity: sevValue, reason: sevReason.trim() }))}
          />
        </div>

        {notice && <p className="text-xs text-emerald-300">{notice}</p>}
        <ErrorNote error={error} />
      </div>
    </Card>
  )
}
