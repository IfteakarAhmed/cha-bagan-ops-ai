import { useState, type ReactNode } from 'react'
import { api, getRole, toErrorInfo, type ErrorInfo } from '../../api'
import { explainGuard } from '../../lib/guards'
import { beforeAfterFromEvents, beforeReading, isSimulated, latestPlan, nextAction, readReading } from '../../lib/guided'
import { roleBlock } from '../../lib/perms'
import type { HistoryEvent, IncidentDetail } from '../../types'
import { ErrorNote } from '../ui/ErrorNote'
import { useToast } from '../ui/Toast'
import { BeforeAfter } from './BeforeAfter'

interface Props {
  incident: IncidentDetail
  events: HistoryEvent[]
  onUpdated: () => void
}

interface Plan {
  title: string
  body: ReactNode
  primary?: { label: string; busyLabel: string; perm: string; blockedReason?: string | null; run: () => Promise<unknown>; done: string }
  secondary?: { label: string; perm: string; run: () => Promise<unknown>; done: string }
  waiting?: string
}

export function StepCard({ incident: i, events, onUpdated }: Props) {
  const toast = useToast()
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<ErrorInfo | null>(null)
  const role = getRole()
  const id = i.incident_id
  const plan = latestPlan(i)
  const action = nextAction(i)
  const attr = i.attribution?.generated ?? null
  const field = attr?.fields?.[0]
  const hold = plan?.holds?.[0]
  const blastCount = i.blast_radius?.services.length
  const chosen = plan?.actions[0]
  const fix = chosen ? `${chosen.action.replace(/[_-]/g, ' ')} on ${chosen.target}` : 'the recommended fix'
  const verified = i.verification?.recovered === true

  const cause = attr?.object
    ? `${attr.object.kind} ${attr.object.name}${field ? `: ${field.field} changed from ${field.previous_value ?? '?'} to ${field.current_value ?? '?'}` : ''}`
    : null

  const escalate = { label: 'Escalate to a human', perm: 'escalate', done: 'Escalated to a human', run: () => api.escalate(id, { reason: 'Escalated for human handling' }) }
  const runFix = () =>
    plan && action
      ? api.executeAction(id, {
          plan_id: plan.plan_id,
          action_id: action.action_id,
          action: action.action,
          target: action.target,
          idempotency_key: `${id}-${plan.plan_id}-${action.action_id}`,
        })
      : Promise.reject(new Error('There is no action left to run'))

  let p: Plan
  switch (i.status) {
    case 'ATTRIBUTED':
      p = {
        title: 'We found the likely cause',
        body: (
          <>
            <p><b>{attr?.symptom_service ?? i.service}</b> is failing for users ({i.severity}).</p>
            <p>{cause ? <>Most likely cause: <b>{cause}</b>.</> : (attr?.summary ?? 'See the details below for the evidence.')}</p>
            <p className="text-slate-400">Next, the system picks the safest fix and checks it against the safety rules.</p>
          </>
        ),
        primary: { label: 'Propose plan', busyLabel: 'Proposing…', perm: 'plan', done: 'Plan proposed', run: () => api.proposePlan(id, {}) },
      }
      break
    case 'PLANNING':
      p = plan
        ? {
            title: 'A fix is ready to run',
            body: (
              <>
                <p>Proposed fix: <b>{fix}</b>.</p>
                {plan.summary && <p className="text-slate-400">{plan.summary}</p>}
                <p>It does not need approval.</p>
              </>
            ),
            primary: { label: 'Run fix', busyLabel: 'Starting…', perm: 'execute', blockedReason: action ? null : 'The plan has no action left to run', done: 'Fix queued', run: runFix },
            secondary: escalate,
          }
        : {
            title: 'No plan yet',
            body: <p>The system has not chosen a fix for <b>{i.service}</b> yet.</p>,
            primary: { label: 'Propose plan', busyLabel: 'Proposing…', perm: 'plan', done: 'Plan proposed', run: () => api.proposePlan(id, {}) },
            secondary: escalate,
          }
      break
    case 'AWAITING_APPROVAL':
      p = {
        title: 'A human must approve this fix',
        body: (
          <>
            <p>Proposed fix: <b>{fix}</b>.</p>
            <p>
              {blastCount !== undefined ? <>It could affect <b>{blastCount}</b> service{blastCount === 1 ? '' : 's'}. </> : null}
              {hold ? explainGuard(hold.held_by[0] ?? 'approval', chosen?.blast_radius) : 'A person has to approve changes to live systems.'}
            </p>
            <p className="text-slate-400">Read the safety checks under Show details if you want the full reasoning.</p>
          </>
        ),
        primary: plan
          ? { label: 'Approve fix', busyLabel: 'Approving…', perm: 'approve', done: 'Fix approved', run: () => api.approveOrReject(i.incident_id, { plan_id: plan.plan_id, decision: 'approve' }) }
          : undefined,
        secondary: plan
          ? { label: 'Reject', perm: 'approve', done: 'Fix rejected', run: () => api.approveOrReject(id, { plan_id: plan.plan_id, decision: 'reject', reason: 'Rejected by operator' }) }
          : undefined,
      }
      break
    case 'EXECUTING':
      p = action
        ? {
            title: 'Approved. Time to run the fix',
            body: <p>Next action: <b>{fix}</b>. The worker applies it after you click.</p>,
            primary: { label: 'Run fix', busyLabel: 'Starting…', perm: 'execute', done: 'Fix queued', run: runFix },
            secondary: escalate,
          }
        : {
            title: 'The fix is being applied',
            body: <p>The action is queued and the worker is applying <b>{fix}</b>. This page refreshes itself.</p>,
            waiting: 'Applying the fix…',
            secondary: escalate,
          }
      break
    case 'VERIFYING':
      p = verified
        ? {
            title: 'Recovery confirmed',
            body: <p><b>{i.service}</b> has recovered{i.verification?.reason ? `: ${i.verification.reason}` : ''}. Close the incident to finish.</p>,
            primary: { label: 'Close incident', busyLabel: 'Closing…', perm: 'close', done: 'Incident closed', run: () => api.close(id, { recovery: i.verification?.reason || 'Verified recovery; closing incident' }) },
          }
        : {
            title: 'The fix is applied. Did it work?',
            body: <p>Check that <b>{i.service}</b> has recovered, then confirm. If it has not, escalate to a human.</p>,
            primary: { label: 'Verify recovery', busyLabel: 'Verifying…', perm: 'verify', done: 'Recovery verified', run: () => api.verify(id, { recovered: true, reason: 'Indicator recovered within objective' }) },
            secondary: escalate,
          }
      break
    case 'ESCALATED':
      p = {
        title: 'Handed to a human',
        body: <p>Automatic handling stopped for <b>{i.service}</b>. When you are ready, resume planning.</p>,
        primary: { label: 'Resume planning', busyLabel: 'Resuming…', perm: 'resume', done: 'Planning resumed', run: () => api.resume(id, { reason: 'Human resumed remediation planning' }) },
      }
      break
    case 'RESOLVED':
      p = {
        title: 'Resolved',
        body: <p><b>{i.service}</b> is back to normal and the incident is closed.</p>,
        secondary: { label: 'Reopen', perm: 'reopen', done: 'Incident reopened', run: () => api.reopen(id, { reason: 'Reopened after recurrence' }) },
      }
      break
    case 'NEEDS_REVIEW':
      p = { title: 'The system needs a person to look', body: <p>It could not decide the cause on its own. Open <b>Show details</b> to review the evidence.</p> }
      break
    default:
      p = { title: 'Looking into it', body: <p><b>{i.service}</b> is failing. The system is working out why. This page refreshes itself.</p>, waiting: 'Working…' }
  }

  async function run(label: string, fn: () => Promise<unknown>) {
    setBusy(true)
    setError(null)
    try {
      await fn()
      toast.success(`${label}.`)
      onUpdated()
    } catch (e) {
      const info = toErrorInfo(e)
      setError(info)
      toast.error(`${label} failed: ${info.message}`)
    } finally {
      setBusy(false)
    }
  }

  const pb = p.primary ? (roleBlock(role, p.primary.perm) ?? p.primary.blockedReason ?? null) : null
  const sb = p.secondary ? roleBlock(role, p.secondary.perm) : null
  // Prefer the latest recovery_verified event; fall back to the incident indicator + verification record.
  const fromEvent = beforeAfterFromEvents(events.length ? events : i.history)
  const ba = fromEvent ?? {
    before: beforeReading(i),
    after: readReading(i.verification?.indicator),
    simulated: isSimulated(i.verification?.indicator),
  }
  const showBeforeAfter = (i.status === 'VERIFYING' && verified) || i.status === 'RESOLVED'

  return (
    <section className="rounded-2xl border border-sky-400/35 bg-slate-900/70 p-6 shadow-[0_0_40px_-18px_rgba(56,189,248,0.6)] backdrop-blur-xl">
      <h2 className="text-2xl font-semibold text-slate-50">{p.title}</h2>
      <div className="mt-3 space-y-1.5 text-base leading-relaxed text-slate-200">{p.body}</div>

      {showBeforeAfter && (
        <div className="mt-5">
          <BeforeAfter before={ba.before} after={ba.after} simulated={ba.simulated} />
        </div>
      )}

      <div className="mt-6 flex flex-wrap items-center gap-5">
        {p.primary && (
          <button
            type="button"
            disabled={busy || pb !== null}
            title={pb ?? p.primary.label}
            onClick={() => p.primary && void run(p.primary.done, p.primary.run)}
            className="rounded-xl border border-sky-300/60 bg-sky-500 px-8 py-4 text-lg font-semibold text-white shadow-[0_10px_30px_-8px_rgba(14,165,233,0.9)] ring-2 ring-sky-300/40 transition-all hover:bg-sky-400 active:scale-[0.98] disabled:cursor-not-allowed disabled:opacity-40 disabled:shadow-none"
          >
            {busy ? p.primary.busyLabel : p.primary.label}
          </button>
        )}
        {p.waiting && (
          <span className="flex items-center gap-2 rounded-xl border border-white/10 bg-white/[0.04] px-6 py-3 text-base text-slate-300">
            <span className="h-2 w-2 animate-pulse rounded-full bg-sky-300" />
            {p.waiting}
          </span>
        )}
        {p.secondary && (
          <button
            type="button"
            disabled={busy || sb !== null}
            title={sb ?? p.secondary.label}
            onClick={() => p.secondary && void run(p.secondary.done, p.secondary.run)}
            className="text-sm text-slate-400 underline decoration-dotted underline-offset-4 hover:text-slate-200 disabled:cursor-not-allowed disabled:opacity-40 disabled:no-underline"
          >
            {p.secondary.label}
          </button>
        )}
      </div>
      {pb && <p className="mt-2 text-xs text-amber-200">{pb}</p>}
      <div className="mt-3">
        <ErrorNote error={error} />
      </div>
    </section>
  )
}
