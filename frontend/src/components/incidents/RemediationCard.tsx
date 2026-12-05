import { api } from '../../api'
import { usePoll } from '../../hooks/usePoll'
import { checkHint, failureWords, fmtValue, prFailed, shortHash, statusWords } from '../../lib/remediation'
import { bst } from '../../lib/time'
import type { IncidentDetail, PullRequest, RemediationLabels } from '../../types'
import { Badge } from '../ui/Badge'
import { Card } from '../ui/Card'

function Labels({ l }: { l: RemediationLabels }) {
  const implemented = l.remediation.startsWith('implemented')
  return (
    <div className="flex flex-wrap items-center gap-2">
      <Badge tone={implemented ? 'good' : 'warn'} title="implemented = a real change in a real git repository (branch, revert, pull request, checks, merge). simulated = a stand-in.">
        {l.remediation}
      </Badge>
      <Badge tone="warn" title="The GitOps controller (the tool that applies merged config to the cluster) is a stand-in here, not a real one.">
        controller: {l.controller === 'n/a' ? 'n/a' : l.controller}
      </Badge>
      <Badge tone="neutral" title="How the recovery was checked: measured = recomputed from telemetry, simulated = a stand-in number.">
        verification: {l.verification}
      </Badge>
    </div>
  )
}

function Failure({ pr }: { pr: PullRequest }) {
  const f = pr.failure
  const failedChecks = (pr.ci?.checks ?? []).filter((c) => !c.passed).map((c) => c.name)
  return (
    <div className="rounded-lg border border-rose-500/50 bg-rose-950/40 p-3" role="alert">
      <p className="font-semibold text-rose-100">
        {pr.ci?.passed === false ? 'CI failed, change rolled back, escalated to a human' : 'The change failed, was rolled back, and is escalated to a human'}
      </p>
      <p className="mt-1 text-sm text-rose-100/90">
        {f ? failureWords(f.kind) : 'The automatic checks failed.'} {f?.reason ?? ''}
        {failedChecks.length > 0 && <> Failed checks: {failedChecks.join(', ')}.</>}
      </p>
      {f?.compensation && f.compensation.length > 0 && (
        <div className="mt-2">
          <div className="text-xs font-semibold uppercase tracking-wider text-rose-200/80">What was undone, in order</div>
          <ol className="mt-1 list-decimal space-y-0.5 pl-5 text-sm text-slate-200">
            {f.compensation.map((c, n) => (
              <li key={n}>
                <span className="font-mono text-xs text-slate-300">{c.step}</span> <Badge tone={c.result === 'ok' ? 'good' : 'bad'}>{c.result}</Badge>
                {c.note && <span className="text-slate-300"> {c.note}</span>}
              </li>
            ))}
          </ol>
          {f.state_restored === false && <p className="mt-1 text-sm font-medium text-rose-100">The original state could not be fully confirmed. A person must check the config.</p>}
          {f.state_restored === true && <p className="mt-1 text-sm text-emerald-200">The config is back to how it was before this change.</p>}
        </div>
      )}
    </div>
  )
}

function Pr({ pr }: { pr: PullRequest }) {
  const failed = prFailed(pr)
  const changes = pr.changes ?? []
  const checks = pr.ci?.checks ?? []
  const syncEvent = pr.events?.find((e) => e.type === 'sync_applied')
  return (
    <div className="space-y-3">
      <div className="flex flex-wrap items-center gap-2">
        <span className="font-mono text-sm font-semibold text-slate-100">{pr.id}</span>
        <Badge tone={failed ? 'bad' : pr.status === 'SYNCED' ? 'good' : 'info'} title={statusWords(pr.status)}>
          {pr.status}
        </Badge>
        <span className="text-sm text-slate-300">{statusWords(pr.status)}</span>
      </div>
      {pr.title && <p className="text-sm text-slate-200">{pr.title}</p>}

      {failed && <Failure pr={pr} />}

      <dl className="grid grid-cols-[auto_1fr] gap-x-4 gap-y-1 text-sm">
        <dt className="text-slate-400" title="The git branch that holds this change">Branch</dt>
        <dd className="font-mono text-slate-100">{pr.branch}{pr.base_branch ? <span className="text-slate-400"> into {pr.base_branch}</span> : null}</dd>
        <dt className="text-slate-400" title="The commit that undoes the bad change">Revert commit</dt>
        <dd className="font-mono text-slate-100">{shortHash(pr.commit?.revert)}</dd>
        <dt className="text-slate-400" title="The commit that put the revert into the main config">Merge commit</dt>
        <dd className="font-mono text-slate-100">{pr.commit?.merge ? shortHash(pr.commit.merge) : 'not merged'}</dd>
      </dl>

      <div>
        <div className="mb-1 text-xs font-semibold uppercase tracking-wider text-slate-400">What the change edits (before to after)</div>
        {changes.length > 0 ? (
          <ul className="space-y-1 text-sm">
            {changes.map((c, n) => (
              <li key={n} className="font-mono text-slate-100">
                {c.field}: <span className="text-rose-200">{fmtValue(c.before)}</span> <span className="text-slate-400">to</span> <span className="text-emerald-200">{fmtValue(c.after)}</span>
              </li>
            ))}
          </ul>
        ) : (
          <p className="text-sm text-slate-400">No field-level list was recorded.</p>
        )}
        {pr.diff && (
          <details className="mt-1">
            <summary className="cursor-pointer text-xs text-slate-400 hover:text-slate-200">Show the raw git diff</summary>
            <pre className="mt-1 max-h-60 overflow-auto rounded-md bg-slate-950/70 p-2 text-xs text-slate-300">{pr.diff}</pre>
          </details>
        )}
      </div>

      <div>
        <div className="mb-1 text-xs font-semibold uppercase tracking-wider text-slate-400">Automatic checks (CI) before merging</div>
        {pr.ci ? (
          <div className="flex flex-wrap items-center gap-2">
            {checks.map((c) => (
              <Badge key={c.name} tone={c.passed ? 'good' : 'bad'} title={checkHint(c.name)}>
                {c.name}: {c.passed ? 'pass' : `fail${c.violations ? ` (${c.violations})` : ''}`}
              </Badge>
            ))}
            {checks.length === 0 && <Badge tone={pr.ci.passed ? 'good' : 'bad'}>{pr.ci.passed ? 'passed' : 'failed'}</Badge>}
            {pr.ci.ci_error && <span className="text-xs text-rose-200">{pr.ci.ci_error}</span>}
          </div>
        ) : (
          <p className="text-sm text-slate-400">The checks have not run yet.</p>
        )}
      </div>

      <div>
        <div className="mb-1 text-xs font-semibold uppercase tracking-wider text-slate-400">Applied to the cluster (GitOps sync)</div>
        {pr.sync?.applied ? (
          <p className="text-sm text-slate-200">
            Applied: live config moved from <span className="font-mono">{shortHash(pr.sync.deployed_before)}</span> to <span className="font-mono">{shortHash(pr.sync.deployed_after)}</span>
            {syncEvent?.at ? <> at {bst(syncEvent.at)}</> : null}.
          </p>
        ) : (
          <p className="text-sm text-slate-400">Not applied yet{failed ? ': the change was rolled back before it reached the cluster' : ''}.</p>
        )}
      </div>
    </div>
  )
}

/** The pull request behind a Git-mode action: branch, diff, CI, merge, sync, and the honest implemented/simulated labels. */
export function RemediationCard({ incident }: { incident: IncidentDetail }) {
  const has = (incident.remediation?.pull_requests.length ?? 0) > 0
  const rep = usePoll(() => api.remediation(incident.incident_id), has ? `rem:${incident.incident_id}:${incident.status}` : null)
  if (!has) return null
  const prs = rep.data?.pull_requests ?? []
  return (
    <Card title="Config change (pull request)" aside={<Labels l={rep.data?.labels ?? incident.remediation!.labels} />}>
      {rep.error && prs.length === 0 && <p className="text-sm text-amber-200">Could not load the pull request details: {rep.error.message}</p>}
      <div className="space-y-5">{prs.map((p) => <Pr key={p.id} pr={p} />)}</div>
    </Card>
  )
}
