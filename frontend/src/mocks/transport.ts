// In-memory stand-in for the backend matching docs/API-CONTRACT.md (slice A6).
import type { Req } from '../api'
import { ApiError } from '../api'
import type {
  ApprovalPayload,
  ClosurePayload,
  ExecuteActionPayload,
  HistoryEvent,
  PullRequest,
  RemediationReport,
  Incident,
  IncidentDetail,
  PipelineStage,
  ReasonPayload,
  ReplayResult,
  ScenarioFile,
  SloConfig,
  SloPatch,
} from '../types'
import { PERMS } from '../lib/perms'
import { compute } from './compute'
import { ATTRIBUTION_VIEW_A, ATTRIBUTION_VIEW_B, DATASETS, DECISION_TIME, initialSlo, SERVICES, type MockDataset } from './data'
import { PLAN_A, PLAN_F, PLAN_G } from './plans'

const STAGES = ['Collect', 'Observe', 'Correlate', 'Attribute', 'Decide', 'Remediate', 'Verify', 'Learn']
const STAGE_MS = 1200
const STOP_AFTER = 4


const slo: SloConfig = initialSlo()
const replayedAt = new Map<string, number>()
const incidents = new Map<string, IncidentDetail>()
const history = new Map<string, HistoryEvent[]>()
let nextEvent = 1
// Mock agent state, shaped like docs/API-CONTRACT.md C2/C3: per-incident autonomy and the global kill switch.
// Language-model mode for demos: add ?mockllm=1 (model answers) or ?mockllm=down (no key, rules fallback) to the page URL.
// Default is the real default: the rules adapter, no language model.
const autonomy = new Map<string, string>()
const agentState = { killSwitch: false }
// Mock Git remediation (B5): one pull request per executed action. Add ?mockci=fail to the page URL to see CI fail and the saga roll back.
const prs = new Map<string, PullRequest[]>()
const ciFails = () => typeof location !== 'undefined' && new URLSearchParams(location.search).get('mockci') === 'fail'
const MOCK_BEFORE: Record<string, string> = {
  'trafficPolicy.connectionPool.tcp.maxConnections': '20',
  'trafficPolicy.connectionPool.http.http1MaxPendingRequests': '10',
}
const hex = (seed: string) => {
  let h = 0
  for (const c of seed) h = (h * 31 + c.charCodeAt(0)) >>> 0
  return (h.toString(16).padStart(8, '0') + '3b9a1c7e5d2f4086a1b3c5d7e9f0').slice(0, 40)
}
function openPullRequest(inc: IncidentDetail, act: { action_id: string; arguments?: Record<string, unknown> | null }) {
  const fail = ciFails()
  const n = (prs.get(inc.incident_id)?.length ?? 0) + 1
  const restore = ((act.arguments?.restore_fields ?? {}) as Record<string, string>)
  const branchHash = hex(inc.incident_id + act.action_id).slice(0, 7)
  const checks = [
    { name: 'schema', passed: true, violations: 0 },
    { name: 'bounds', passed: true, violations: 0 },
    { name: 'secrets', passed: !fail, violations: fail ? 2 : 0 },
  ]
  const at = new Date().toISOString()
  const pr: PullRequest = {
    id: `PR-${String(n).padStart(3, '0')}`,
    kind: 'revert',
    branch: `revert/${inc.incident_id}-${branchHash}`,
    base_branch: 'main',
    title: `Revert the config change behind ${inc.incident_id}`,
    status: fail ? 'CLOSED' : 'SYNCED',
    merge_status: fail ? 'not_merged' : 'merged',
    commit: { base: hex('base' + inc.incident_id), target: hex('target' + inc.incident_id), target_change_event: 'CHG-0021', revert: hex('revert' + inc.incident_id), merge: fail ? null : hex('merge' + inc.incident_id) },
    diff: Object.entries(restore).map(([f, v]) => `-${f}: ${MOCK_BEFORE[f] ?? '?'}\n+${f}: ${v}`).join('\n'),
    ci: { passed: !fail, files_checked: 1, checks, violations: fail ? [{ check: 'secrets', note: 'a field name looks like a credential' }] : [], duration_ms: 420 },
    sync: { applied: !fail, deployed_before: fail ? null : hex('target' + inc.incident_id), deployed_after: fail ? null : hex('merge' + inc.incident_id), controller: 'simulated' },
    failure: fail
      ? {
          kind: 'ci_failed',
          reason: 'The secrets check found a field that looks like a credential.',
          state_restored: true,
          compensation: [
            { step: 'close_pull_request', result: 'ok', note: `${`PR-${String(n).padStart(3, '0')}`} closed` },
            { step: 'delete_branch', result: 'ok', note: `branch revert/${inc.incident_id}-${branchHash} deleted (local and remote)` },
            { step: 'restore_state', result: 'ok', note: 'main has the content it had before the pull request; deployed config is unchanged' },
          ],
        }
      : null,
    changes: Object.entries(restore).map(([field, after]) => ({ field, before: MOCK_BEFORE[field] ?? null, after })),
    events: [
      { type: 'pr_opened', at, note: 'pull request opened' },
      { type: fail ? 'ci_failed' : 'ci_passed', at, note: fail ? 'CI failed' : 'CI passed' },
      ...(fail ? [{ type: 'remediation_compensated', at, note: 'rolled back' }] : [{ type: 'pr_merged', at, note: 'merged' }, { type: 'sync_applied', at, note: 'sync applied' }]),
    ],
  }
  prs.set(inc.incident_id, [...(prs.get(inc.incident_id) ?? []), pr])
  for (const e of pr.events ?? []) event(inc.incident_id, e.type, 'git-adapter', 'platform', e.note ?? e.type, e.at)
  return pr
}
function remediationReport(id: string): RemediationReport {
  const list = prs.get(id) ?? []
  return {
    incident_id: id,
    configured_adapter: 'git',
    labels: {
      remediation: list.length ? 'implemented (git)' : 'not executed',
      controller: list.length ? 'simulated' : 'n/a',
      verification: list.some((p) => p.status === 'SYNCED') ? 'simulated (RECOVERED)' : 'not yet verified',
    },
    pull_requests: list,
    note: list.length ? null : 'No pull request yet.',
  }
}

const DEFAULT_LEVEL = 'L1'
const LEVELS = ['L0', 'L1', 'L2', 'L3']
const llmMode = (): 'rules' | 'llm' | 'down' => {
  const m = typeof location === 'undefined' ? null : new URLSearchParams(location.search).get('mockllm')
  return m === '1' ? 'llm' : m === 'down' ? 'down' : 'rules'
}
const MOCK_MODEL = 'gemini-3.8-flash'

const notFound = (kind: string, id: string) =>
  new ApiError(404, { error: 'UNKNOWN_REFERENCE', message: `${kind} '${id}' was not found`, detail: { kind, id } })
const delay = <T>(v: T) => new Promise<T>((r) => setTimeout(() => r(v), 90)).then((x) => structuredClone(x))

function requirePerm(req: Req, perm: string) {
  const allowed = PERMS[req.role] ?? []
  if (!allowed.includes(perm)) {
    const holders = Object.entries(PERMS)
      .filter(([, ps]) => ps.includes(perm))
      .map(([r]) => r)
    throw new ApiError(403, {
      error: 'FORBIDDEN_ROLE',
      message: `Role '${req.role}' does not have permission '${perm}'`,
      detail: { permission: perm, presented_role: req.role, roles_with_permission: holders },
    })
  }
}

function event(entity: string, type: string, actor: string, role: string, note: string, at = new Date().toISOString(), extra: Partial<HistoryEvent> = {}) {
  const list = history.get(entity) ?? []
  const ev: HistoryEvent = { id: nextEvent++, seq: list.length + 1, type, at, actor, role, entity_id: entity, note, ...extra }
  list.push(ev)
  history.set(entity, list)
  return ev
}

function transition(inc: IncidentDetail, to: string, req: { actor: string; role: string }, reason: string) {
  const from = inc.status
  inc.status = to
  inc.updated_at = new Date().toISOString()
  event(inc.incident_id, 'status_changed', req.actor, req.role, `${from} -> ${to}: ${reason}`, inc.updated_at, { before: from, after: to })
  return { from, to }
}

// Mock stand-in for the backend VerificationService: the platform re-measures, the caller's opinion never decides.
// Mock-only demo profile per scenario letter: what each successive verification attempt finds.
type VStatus = 'RECOVERED' | 'NOT_RECOVERED' | 'INSUFFICIENT_DATA'
const MOCK_VERIFY: Record<string, { method: 'measured' | 'simulated'; attempts: VStatus[] }> = {
  A: { method: 'simulated', attempts: ['RECOVERED'] },
  B: { method: 'measured', attempts: ['RECOVERED'] },
  F: { method: 'measured', attempts: ['INSUFFICIENT_DATA', 'RECOVERED'] },
  G: { method: 'measured', attempts: ['NOT_RECOVERED'] },
}
const verifyAttempts = new Map<string, number>()

function measure(inc: IncidentDetail, trigger: 'auto' | 'manual') {
  const actor = { actor: 'ops-verifier', role: 'platform' }
  const prof = MOCK_VERIFY[inc.scenario ?? ''] ?? { method: 'measured' as const, attempts: ['RECOVERED' as VStatus] }
  const n = verifyAttempts.get(inc.incident_id) ?? 0
  verifyAttempts.set(inc.incident_id, n + 1)
  const status = prof.attempts[Math.min(n, prof.attempts.length - 1)]
  const sli = inc.indicator?.services?.find((x) => x.service === inc.service && x.indicator)?.indicator ?? inc.indicator?.services?.find((x) => x.indicator)?.indicator
  const b = sli?.user_visible
  const budget = 1 - (sli?.objective ?? 0.999)
  const rate = (er: number) => ({ errors: Math.round(er * (b?.total ?? 0)), total: b?.total ?? 0, error_rate: er, burn_rate: er / budget })
  const before = b ? { errors: b.errors, total: b.total, error_rate: b.error_rate, burn_rate: b.burn_rate } : null
  const after = status === 'INSUFFICIENT_DATA' ? null : rate(status === 'RECOVERED' ? 0.0002 : (b?.error_rate ?? 0.1) * 0.8)
  const reason =
    status === 'RECOVERED'
      ? 'burn rate fell below the recovery threshold'
      : status === 'NOT_RECOVERED'
        ? 'the error rate is still above the objective after the change'
        : 'not enough requests since the change to decide'
  const payload = { status, method: prof.method, before, after, threshold_burn_below: 1, reason, trigger, recovered: status === 'RECOVERED' }
  const type = status === 'RECOVERED' ? 'recovery_verified' : status === 'NOT_RECOVERED' ? 'verification_failed' : 'verification_inconclusive'
  const note =
    status === 'RECOVERED' ? `recovery verified (${prof.method}): ${reason}; closure by a human is next` : status === 'NOT_RECOVERED' ? `indicator did not recover (${prof.method}): ${reason}; back to PLANNING` : `verification inconclusive: ${reason}`
  inc.verification = status === 'RECOVERED' ? { recovered: true, reason, indicator: { ...payload }, incident_id: inc.incident_id } : null
  const ev = event(inc.incident_id, type, actor.actor, actor.role, note, new Date().toISOString(), { payload })
  const transitions = status === 'NOT_RECOVERED' ? [transition(inc, 'PLANNING', actor, reason)] : []
  return { ev, transitions, status }
}

function pipeline(ds: MockDataset) {
  const started = replayedAt.get(ds.dataset_id)
  if (started === undefined) return null
  const step = Math.floor((Date.now() - started) / STAGE_MS)
  const stages: PipelineStage[] = STAGES.map((name, i) => {
    if (i > STOP_AFTER) return { name, status: 'pending' as const, reason: i === STOP_AFTER + 1 ? 'not started: chain ended at Decide' : null }
    if (i < step) return { name, status: i === STOP_AFTER ? ('ended' as const) : ('done' as const), reason: null }
    return { name, status: i === step ? ('running' as const) : ('pending' as const), reason: null }
  })
  const finished = step > STOP_AFTER
  if (finished) stages[STOP_AFTER].reason = 'plan proposed; waiting for approval, no action executed'
  return { stages, end_reason: finished ? 'Decide: plan proposed; waiting for human approval (safety gate: approval)' : null }
}

function planFor(scenario: string) {
  if (scenario === 'A') return PLAN_A
  if (scenario === 'F') return PLAN_F
  if (scenario === 'G') return PLAN_G
  return null
}

function load(ds: MockDataset) {
  replayedAt.set(ds.dataset_id, Date.now())
  if (incidents.has(ds.incident_id)) return
  const b = ds.scenario === 'B'
  const view = b ? ATTRIBUTION_VIEW_B : ATTRIBUTION_VIEW_A
  incidents.set(ds.incident_id, {
    incident_id: ds.incident_id,
    title: ds.title,
    scenario: ds.scenario,
    service: ds.service,
    dataset_id: ds.dataset_id,
    severity: b ? 'SEV-3' : 'SEV-1',
    severity_reason: view.impact?.severity?.reason ?? null,
    severity_set_by: 'platform',
    status: b ? 'NEEDS_REVIEW' : 'ATTRIBUTED', // like the real backend right after attribution: the plan comes next
    opened_at: '2026-12-02T20:00:30Z',
    opened_by: 'system',
    updated_at: DECISION_TIME,
    closed_at: null,
    blast_radius: view.impact?.blast_radius ?? null,
    verification: null,
    closure: null,
    attribution: { generated: view.attribution, generated_event_id: 3, review: null },
    plans: [],
    indicator: null,
    history: [],
  })
  const who = 'system'
  event(ds.incident_id, 'incident_detected', who, 'platform', `anomaly first observed on ${ds.service}`, '2026-12-02T20:00:30Z')
  event(ds.incident_id, 'indicator_computed', who, 'platform', 'indicator, exclusions and burn rate computed', DECISION_TIME)
  if (!b) {
    event(ds.incident_id, 'cause_attributed', who, 'platform', 'DestinationRule/ledger-service maxConnections 200 -> 20', DECISION_TIME)
  } else {
    event(ds.incident_id, 'cause_declined', who, 'platform', 'canary-only failure; routed to manual review', DECISION_TIME)
  }
  event(ds.incident_id, 'severity_changed', who, 'platform', `severity set to ${b ? 'SEV-3' : 'SEV-1'}`, DECISION_TIME, { before: null, after: b ? 'SEV-3' : 'SEV-1' })
}

const byDataset = (id: string) => DATASETS.find((d) => d.dataset_id === id || d.scenario === id)

function hydrateDetail(inc: IncidentDetail): IncidentDetail {
  const ds = byDataset(inc.dataset_id)
  const sli = ds ? compute(ds, slo) : null
  return {
    ...inc,
    indicator: sli
      ? { available: true, reading: 'corrected (Part II, Section 17)', services: [{ service: inc.service, edge_path: true, indicator: sli, reason: null }] }
      : { available: false, reason: 'dataset not loaded' },
    history: history.get(inc.incident_id) ?? [],
    remediation: prs.get(inc.incident_id)?.length
      ? {
          labels: remediationReport(inc.incident_id).labels,
          pull_requests: prs.get(inc.incident_id)!.map((p) => ({ id: p.id, kind: p.kind, branch: p.branch, status: p.status, merge_status: p.merge_status, revert_commit: p.commit?.revert, ci_passed: p.ci?.passed, synced: p.status === 'SYNCED' })),
          href: `/incidents/${inc.incident_id}/remediation`,
        }
      : null,
  }
}

// Fake active dataset folder for POST /admin/dataset (paths containing 'missing', 'nope' or 'noindex' fail, like the API).
let mockDatasetDir = 'fixtures/ (mock)'

function scenarios(): ScenarioFile[] {
  return DATASETS.map((d) => ({
    path: d.file,
    dataset_id: d.dataset_id,
    replayable: true,
    scenario: d.scenario,
    title: d.title,
    requirements: ['R1', 'R2', 'R3'],
    expected_counts: { request_observations: d.total },
    loaded: replayedAt.has(d.dataset_id),
    loaded_counts: replayedAt.has(d.dataset_id) ? { request_observations: d.total } : undefined,
    last_replayed_at: replayedAt.has(d.dataset_id) ? new Date(replayedAt.get(d.dataset_id)!).toISOString() : null,
    pipeline: pipeline(d),
  }))
}

function replay(file: string): ReplayResult {
  const ds = DATASETS.find((d) => d.file === file)
  if (!ds) throw notFound('fixture', file)
  load(ds)
  return {
    dataset_id: ds.dataset_id,
    file: ds.file,
    scenario: ds.scenario,
    title: ds.title,
    reading: 'corrected (Part II, Section 17)',
    format: 'compact',
    status: 'loaded',
    reason: null,
    counts: { request_observations: ds.total },
    duplicates_dropped: {},
    flags: {},
    unknown_services: [],
    directory_source: 'fixture',
    window_start: '2026-12-02T20:00:00Z',
    window_end: DECISION_TIME,
    now: DECISION_TIME,
  }
}

function putSlo(p: SloPatch) {
  const target = p.service ? slo.services.find((x) => x.service === p.service) : slo.services[0]
  if (!target) throw notFound('service', p.service ?? '')
  if (p.objective !== undefined) {
    if (!(p.objective > 0 && p.objective < 1)) {
      throw new ApiError(400, { error: 'INVALID_INPUT', message: `objective must be between 0 and 1 (exclusive), got ${p.objective}`, detail: { field: 'objective' } })
    }
    target.objective = p.objective
    target.error_budget_fraction = 1 - p.objective
  }
  if (p.window_days !== undefined) target.window_days = p.window_days
  if (p.long_window_assumption) slo.long_window_assumption = p.long_window_assumption
  for (const [id, enabled] of Object.entries(p.exclusions ?? {})) {
    const r = slo.exclusions.find((e) => e.id === id)
    if (!r) throw notFound('exclusion', id)
    r.enabled = enabled
  }
  slo.last_change_event_id = nextEvent++
  const loaded = DATASETS.filter((d) => replayedAt.has(d.dataset_id))
  return {
    ...slo,
    recomputed: loaded.map((d) => {
      const r = compute(d, slo)
      return {
        dataset_id: d.dataset_id,
        scenario: d.scenario,
        service: d.service,
        objective: r.objective,
        user_visible: r.user_visible,
        budget_remaining_fraction: r.budget?.remaining_fraction ?? null,
        decision: r.ladder?.decision ?? null,
        history_event_id: nextEvent++,
      }
    }),
  }
}

function invalidTransition(inc: IncidentDetail, attempted: string) {
  throw new ApiError(409, {
    error: 'INVALID_TRANSITION',
    message: `The incident is ${inc.status}; ${attempted} is not valid from there. It stays ${inc.status}`,
    detail: { incident_id: inc.incident_id, current_status: inc.status, attempted, prior_state_retained: true },
  })
}

function proposePlan(inc: IncidentDetail, req: { actor: string; role: string }) {
  if (inc.status !== 'ATTRIBUTED' && inc.status !== 'PLANNING') invalidTransition(inc, 'PLAN')
  const base = planFor(inc.scenario ?? 'A') ?? PLAN_A
  const copy = structuredClone(base)
  inc.plans.push(copy)
  const nextStatus = copy.verdict === 'refused_and_escalated' ? 'ESCALATED' : copy.verdict === 'held_for_approval' ? 'AWAITING_APPROVAL' : 'PLANNING'
  const ev = event(inc.incident_id, 'plan_proposed', req.actor, req.role, copy.summary)
  const tr = transition(inc, nextStatus, req, `plan ${copy.plan_id} (${copy.verdict ?? 'allowed'})`)
  const gateNote =
    copy.verdict === 'refused_and_escalated'
      ? `${copy.refusals?.[0]?.guard ?? 'a guard'} refused ${copy.refusals?.[0]?.action_id ?? 'the action'}: ${copy.refusals?.[0]?.reason ?? ''}`
      : copy.verdict === 'held_for_approval'
        ? `held_for_approval: ${copy.holds?.[0]?.held_by.join(', ') ?? ''}`
        : null
  if (copy.verdict === 'refused_and_escalated') {
    event(inc.incident_id, 'action_refused', 'safety-gate', 'platform', gateNote ?? '')
    event(inc.incident_id, 'incident_escalated', 'safety-gate', 'platform', `refused_and_escalated by ${copy.refusals?.[0]?.guard ?? 'a guard'}`)
  } else if (gateNote) {
    event(inc.incident_id, 'approval_requested', 'safety-gate', 'platform', gateNote)
  }
  return {
    incident_id: inc.incident_id,
    status: inc.status,
    plan_id: copy.plan_id,
    verdict: copy.verdict ?? 'allowed',
    plan: copy,
    ladder: copy.ladder ?? null,
    holds: copy.holds ?? [],
    refusals: copy.refusals ?? [],
    event: ev,
    transitions: [tr],
  }
}

function adapterBlock() {
  const m = llmMode()
  return {
    configured: m === 'rules' ? 'rules' : 'llm',
    in_use: m === 'llm' ? 'llm' : 'rules',
    is_language_model: m === 'llm',
    fallback_active: m === 'down',
    fallback_reason: m === 'down' ? 'LLM_API_KEY is not set, so the rules answered' : null,
  }
}

// Mock of POST /incidents/{id}/agent/run (C2): reads, explains, proposes through the normal plan path; the safety chain decides.
// Every mock plan is held or refused, so the mock never reports "acted".
async function agentRun(inc: IncidentDetail, req: Req) {
  requirePerm(req, 'agent_run')
  if (inc.status !== 'ATTRIBUTED' && inc.status !== 'PLANNING')
    throw new ApiError(409, {
      error: 'INVALID_TRANSITION',
      message: `The incident is ${inc.status}; the agent runs from ATTRIBUTED or PLANNING. It stays ${inc.status}`,
      detail: { kind: inc.status === 'DETECTED' || inc.status === 'ATTRIBUTING' ? 'agent_needs_attribution' : 'agent_not_applicable', current_status: inc.status, prior_state_retained: true },
    })
  const kill = agentState.killSwitch
  const level = kill ? 'L0' : (autonomy.get(inc.incident_id) ?? DEFAULT_LEVEL)
  const ad = adapterBlock()
  await new Promise((r) => setTimeout(r, 900))
  const agentActor = { actor: 'agent', role: 'auto_agent' }
  const stepList: Record<string, unknown>[] = []
  const step = (kind: string, tool: string | null, summary: string, extra: Record<string, unknown> = {}) => {
    const p = { step: stepList.length + 1, kind, tool, tool_call: tool !== null, adapter: ad.in_use, used: true, rejected_by: null, input_digest: Math.random().toString(16).slice(2, 14), summary, guardrails: [], duration_ms: 20 + stepList.length * 17, tokens: ad.in_use === 'llm' ? 240 : 0, ...extra }
    stepList.push(p)
    event(inc.incident_id, 'agent_step', agentActor.actor, agentActor.role, `step ${p.step} ${kind}: ${summary}`, undefined, { payload: p })
  }
  const obj = inc.attribution?.generated?.object
  step('observe', 'list_changes', obj ? `Read the stored attribution: ${obj.kind}/${obj.name} changed.` : 'Read the stored attribution.')

  // C3: advisory readings, only with a language model configured and above L0. They never decide.
  if (ad.configured === 'llm' && level !== 'L0') {
    const ev = (a: Record<string, unknown>) => event(inc.incident_id, 'ai_assessment', 'agent', 'auto_agent', String(a.note), undefined, { payload: { advisory: true, decision_authority: 'rules', ...a } })
    if (ad.in_use === 'llm') {
      ev({ task: 'intent_assessment', status: 'accepted', model: MOCK_MODEL, adapter: 'llm', tokens: 412, latency_ms: 1180, output: { reading: 'deliberate_mitigation', cited_evidence_ids: ['CHG-0021', 'LOG-A1'], uncertainty_note: 'The commit message says hotfix, but nothing shows who approved it.' }, rules_reading: { reading: 'deliberate_mitigation' }, comparison: 'agree', model_reading: 'deliberate_mitigation', rules_reading_value: 'deliberate_mitigation', manual_review: false, note: 'intent_assessment: advisory model reading stored beside the rules\' reading (agree). The rules\' result is not changed.' })
      ev({ task: 'failure_mode_reading', status: 'accepted', model: MOCK_MODEL, adapter: 'llm', tokens: 233, latency_ms: 740, output: { failure_mode: 'UO', cited_log_ids: ['LOG-A1', 'LOG-A2'], reason: 'The proxy logs show reset reason overflow on every failing request.' }, rules_reading: { failure_mode: 'UO' }, comparison: 'agree', model_reading: 'UO', rules_reading_value: 'UO', manual_review: false, note: 'failure_mode_reading: advisory model reading stored beside the rules\' reading (agree). The rules\' result is not changed.' })
      ev({ task: 'operator_narrative', status: 'rejected', model: MOCK_MODEL, adapter: 'llm', tokens: 301, latency_ms: 910, output: null, comparison: 'not_compared', manual_review: true, rejected_by: 'output', reason: 'invented_probability: the narrative quoted a probability the platform cannot compute', note: 'operator_narrative: the model\'s reply was rejected by the output guardrail. The rules\' reading stands.' })
      step('advisory', null, 'Three advisory readings recorded: two accepted, one rejected by the output guardrail.', { rejected_by: null })
    } else {
      for (const task of ['intent_assessment', 'failure_mode_reading', 'operator_narrative'])
        ev({ task, status: 'unavailable', model: null, adapter: 'rules', output: null, comparison: 'not_compared', manual_review: true, reason: ad.fallback_reason, note: `${task}: no language-model reading (${ad.fallback_reason}); the rules' reading stands and the record is marked for manual review.` })
      event(inc.incident_id, 'adapter_fallback', 'agent', 'auto_agent', `language model unavailable: ${ad.fallback_reason}`, undefined, { payload: { reason: ad.fallback_reason } })
      step('advisory', null, 'No language-model reading: the rules answered. Marked for manual review.', { adapter: 'rules' })
    }
  }

  let outcome: string
  let planId: string | null = null
  let verdict: string | null = null
  let said: string
  if (level === 'L0') {
    outcome = kill ? 'observe_only_kill_switch' : 'observe_only'
    step('explain', null, kill ? 'Kill switch is on: explained the evidence, proposed nothing.' : 'At L0 the agent explains only: proposed nothing.')
    said = `I read the stored attribution${obj ? ` (${obj.kind}/${obj.name})` : ''} and explained it. ${kill ? 'The kill switch is on' : 'This incident is at L0'}, so I did not propose a plan.`
  } else {
    const r = proposePlan(inc, { actor: 'agent', role: 'auto_agent' })
    const act = r.plan.actions[0]
    planId = r.plan_id
    verdict = r.verdict
    const held = r.holds[0]
    const refused = r.refusals[0]
    step('plan', 'propose_plan', `Chose ${act?.action} on ${act?.target} from the recovery ladder and submitted ${r.plan_id} to the safety chain.`)
    if (refused) {
      outcome = 'refused_and_escalated'
      said = `I proposed ${r.plan_id}: ${act?.action} on ${act?.target}. The safety chain refused it at ${refused.guard}: ${refused.reason} The incident is escalated. I did not run anything.`
    } else if (held) {
      outcome = 'held_for_human'
      said = `I proposed ${r.plan_id}: ${act?.action} on ${act?.target}. The safety chain held it for human approval (${held.held_by.join(', ')}). I did not run anything.`
    } else {
      outcome = level === 'L3' ? 'acted' : 'proposed'
      said = `I proposed ${r.plan_id}: ${act?.action} on ${act?.target}. Every guard passed${level === 'L3' ? '.' : `, but at ${level} a person runs it.`}`
    }
  }
  event(inc.incident_id, 'agent_run_finished', agentActor.actor, agentActor.role, `agent run finished: ${outcome}. ${said}`, undefined, { payload: { outcome, what_i_did: said } })
  return { incident_id: inc.incident_id, status: inc.status, outcome, what_i_did: said, adapter: ad, autonomy: { level, kill_switch: kill }, plan_id: planId, verdict, flags: [], steps: stepList }
}

async function route(req: Req): Promise<unknown> {
  const { method, path, query, body } = req
  const seg = path.split('/').filter(Boolean).map(decodeURIComponent)
  if (method === 'GET' && path === '/readyz')
    return {
      status: 'READY',
      profile: 'mock',
      execution: 'allowed',
      checks: { database: 'UP', event_store: 'WRITABLE', ai: 'UP (rules adapter, mock)' },
    }
  if (method === 'GET' && path === '/services') return { dataset_id: null, directory_source: 'mock', services: SERVICES }
  if (path === '/slo') return method === 'GET' ? slo : putSlo(body as SloPatch)
  if (method === 'GET' && path === '/scenarios') return { fixtures_dir: mockDatasetDir, active_dataset: mockDatasetDir, scenarios: scenarios() }
  if (method === 'POST' && path === '/admin/dataset') {
    requirePerm(req, 'load_dataset')
    const dir = String((body as { path?: unknown } | undefined)?.path ?? '').trim()
    const bad = (message: string) => new ApiError(400, { error: 'INVALID_INPUT', message, detail: { path: dir } })
    if (!dir.startsWith('/')) throw bad('Use an absolute path (starting with /), not a relative one.')
    if (dir.includes('missing') || dir.includes('nope')) throw bad(`The folder does not exist: ${dir}`)
    if (dir.includes('noindex')) throw bad('The folder has no index.json. A dataset folder needs the same layout as fixtures/.')
    mockDatasetDir = dir
    return { active_dataset: dir, reset: true, scenarios: scenarios() }
  }
  if (method === 'POST' && path === '/scenarios/replay') return replay(query?.file ?? '')
  if (method === 'GET' && seg[0] === 'scenarios' && seg[2] === 'indicator') {
    const ds = byDataset(seg[1])
    if (!ds || !replayedAt.has(ds.dataset_id)) throw notFound('scenario', seg[1])
    const r = compute(ds, slo)
    return {
      dataset_id: ds.dataset_id,
      scenario: ds.scenario,
      reading: 'corrected (Part II, Section 17)',
      decision_time: DECISION_TIME,
      window_start: '2026-12-02T20:00:00Z',
      window_end: DECISION_TIME,
      long_window_assumption: slo.long_window_assumption,
      services: [{ service: ds.service, edge_path: true, indicator: r, reason: null }],
    }
  }
  if (method === 'GET' && seg[0] === 'scenarios' && seg[2] === 'attribution') {
    const ds = byDataset(seg[1])
    if (!ds || !replayedAt.has(ds.dataset_id)) throw notFound('scenario', seg[1])
    return ds.scenario === 'A' ? ATTRIBUTION_VIEW_A : ATTRIBUTION_VIEW_B
  }
  if (method === 'GET' && seg[0] === 'scenarios' && seg[2] === 'impact') {
    const ds = byDataset(seg[1])
    if (!ds || !replayedAt.has(ds.dataset_id)) throw notFound('scenario', seg[1])
    return ds.scenario === 'A' ? ATTRIBUTION_VIEW_A.impact : ATTRIBUTION_VIEW_B.impact
  }
  if (method === 'GET' && path === '/observations') return { items: [] }

  if (method === 'GET' && path === '/agent/status') {
    const ad = adapterBlock()
    return {
      ready: true,
      adapter: {
        ...ad,
        ...(ad.configured === 'llm' ? { model: MOCK_MODEL, circuit_breaker: { state: 'closed', consecutive_failures: 0, last_failure: null, retry_in_seconds: null }, advisory_tasks: ['intent_assessment', 'failure_mode_reading', 'operator_narrative'] } : {}),
        description: ad.in_use === 'llm' ? `OpenAI-compatible language model (${MOCK_MODEL})` : 'rules: deterministic, no language model, no network',
      },
      autonomy: { default: DEFAULT_LEVEL, kill_switch: agentState.killSwitch, kill_switch_source: agentState.killSwitch ? 'operator' : null, effective_default: agentState.killSwitch ? 'L0' : DEFAULT_LEVEL },
      budgets: { max_agent_steps: 12, max_tool_calls: 30, max_tokens: 60000, max_identical_plans: 2 },
      guardrails: ['input', 'output', 'tool', 'policy', 'budget'],
    }
  }
  if (method === 'POST' && path === '/agent/kill-switch') {
    requirePerm(req, 'kill_switch')
    const p = body as { on?: boolean; reason?: string }
    if (typeof p.on !== 'boolean') throw new ApiError(400, { error: 'INVALID_INPUT', message: "'on' must be true or false", detail: { field: 'on' } })
    if (!p.reason?.trim()) throw new ApiError(400, { error: 'INVALID_INPUT', message: "'reason' is required", detail: { field: 'reason' } })
    const before = agentState.killSwitch
    agentState.killSwitch = p.on
    for (const inc of incidents.values()) event(inc.incident_id, 'kill_switch_changed', req.actor, req.role, `kill switch ${p.on ? 'ON: every incident is at L0 (observe only)' : 'OFF'} - ${p.reason}`, undefined, { payload: { on: p.on, before, reason: p.reason } })
    return { kill_switch: p.on, before, event_id: nextEvent, recorded_by: req.actor }
  }

  if (method === 'GET' && path === '/incidents') {
    return [...incidents.values()]
      .filter(
        (i) =>
          (!query?.severity || i.severity === query.severity) &&
          (!query?.status || i.status === query.status) &&
          (!query?.service || i.service === query.service),
      )
      .map(
        ({ blast_radius: _b, verification: _v, closure: _c, attribution: _a, plans: _p, indicator: _in, history: _h, ...row }): Incident => row,
      )
  }

  if (seg[0] === 'incidents' && seg[1]) {
    const inc = incidents.get(seg[1])
    if (!inc) throw notFound('incident', seg[1])
    if (method === 'GET' && seg.length === 2) return hydrateDetail(inc)
    if (method === 'GET' && seg[2] === 'remediation') return remediationReport(inc.incident_id)
    if (method === 'GET' && seg[2] === 'timeline') return { entity_id: inc.incident_id, events: history.get(inc.incident_id) ?? [] }

    if (method === 'PATCH' && seg.length === 2) {
      const p = body as { severity?: string; status?: string; reason?: string }
      if (!p.reason?.trim()) throw new ApiError(400, { error: 'INVALID_INPUT', message: 'reason is required', detail: { field: 'reason' } })
      if (p.severity) requirePerm(req, 'patch_severity')
      if (p.status) requirePerm(req, 'review_attribution')
      const before = { severity: inc.severity, severity_reason: inc.severity_reason, severity_set_by: inc.severity_set_by }
      if (p.severity) {
        inc.severity = p.severity
        inc.severity_reason = p.reason
        inc.severity_set_by = req.actor
      }
      if (p.status) inc.status = p.status
      inc.updated_at = new Date().toISOString()
      const ev = event(inc.incident_id, 'severity_changed', req.actor, req.role, p.reason, inc.updated_at, { before, after: { severity: inc.severity, status: inc.status } })
      return { incident_id: inc.incident_id, status: inc.status, severity: inc.severity, severity_reason: inc.severity_reason, event: ev }
    }

    if (method === 'POST' && seg[2] === 'plans') {
      requirePerm(req, 'plan')
      return proposePlan(inc, req)
    }

    if (method === 'PUT' && seg[2] === 'autonomy') {
      requirePerm(req, 'set_autonomy')
      const p = body as { level?: string; reason?: string }
      if (!p.level || !LEVELS.includes(p.level))
        throw new ApiError(400, { error: 'INVALID_INPUT', message: "'level' must be one of L0, L1, L2, L3", detail: { field: 'level', allowed: 'L0|L1|L2|L3' } })
      if (!p.reason?.trim()) throw new ApiError(400, { error: 'INVALID_INPUT', message: "'reason' is required", detail: { field: 'reason' } })
      const before = agentState.killSwitch ? 'L0' : (autonomy.get(inc.incident_id) ?? DEFAULT_LEVEL)
      autonomy.set(inc.incident_id, p.level)
      event(inc.incident_id, 'autonomy_changed', req.actor, req.role, `autonomy ${before} -> ${p.level} set by ${req.actor}: ${p.reason}`, undefined, { payload: { from: before, to: p.level, reason: p.reason } })
      return { incident_id: inc.incident_id, autonomy: p.level, before, kill_switch: agentState.killSwitch, note: agentState.killSwitch ? 'The kill switch is on: the effective level stays L0 until it is turned off.' : null }
    }

    if (method === 'POST' && seg[2] === 'agent' && seg[3] === 'run') return agentRun(inc, req)

    if (method === 'POST' && seg[2] === 'approvals') {
      requirePerm(req, 'approve')
      if (inc.status !== 'AWAITING_APPROVAL') invalidTransition(inc, 'APPROVE_OR_REJECT')
      const p = body as ApprovalPayload
      if (p.decision === 'reject' && !p.reason?.trim()) throw new ApiError(400, { error: 'INVALID_INPUT', message: 'reason is required to reject', detail: { field: 'reason' } })
      const plan = inc.plans.find((pl) => pl.plan_id === p.plan_id)
      if (!plan) throw notFound('plan', p.plan_id)
      for (const act of plan.actions) {
        if (!p.action_id || act.action_id === p.action_id) act.approval = `${p.decision === 'approve' ? 'approved' : 'rejected'} by ${req.actor}`
      }
      const ev = event(inc.incident_id, 'approval_decided', req.actor, req.role, `${p.decision} ${p.plan_id}${p.reason ? `: ${p.reason}` : ''}`)
      const tr = transition(inc, p.decision === 'approve' ? 'EXECUTING' : 'NEEDS_REVIEW', req, `approval ${p.decision}`)
      return { incident_id: inc.incident_id, status: inc.status, event: ev, transitions: [tr], plan_id: p.plan_id, decision: p.decision }
    }

    if (method === 'POST' && seg[2] === 'actions') {
      requirePerm(req, 'execute')
      if (inc.status !== 'EXECUTING' && inc.status !== 'PLANNING') invalidTransition(inc, 'EXECUTE')
      const p = body as ExecuteActionPayload
      const plan = inc.plans.find((pl) => pl.plan_id === p.plan_id)
      const act = plan?.actions.find((a) => a.action_id === p.action_id)
      if (!act) throw notFound('action', p.action_id)
      if (act.requires_approval && !act.approval.startsWith('approved')) {
        throw new ApiError(409, {
          error: 'APPROVAL_MISSING',
          message: `Action ${act.action_id} needs approval before execution`,
          detail: { plan_id: p.plan_id, action_id: act.action_id, current_status: inc.status, prior_state_retained: true },
        })
      }
      act.executed = true
      const pr = openPullRequest(inc, act)
      if (pr.failure) {
        const ev = event(inc.incident_id, 'action_failed', req.actor, req.role, `${act.action} on ${act.target} failed: ${pr.failure.reason}`)
        event(inc.incident_id, 'incident_escalated', 'worker', 'platform', 'CI failed, change rolled back, escalated to a human')
        const tr = transition(inc, 'ESCALATED', req, 'remediation failed and was compensated')
        return { incident_id: inc.incident_id, status: inc.status, event: ev, transitions: [tr], replayed: false }
      }
      const ev = event(inc.incident_id, 'action_executed', req.actor, req.role, `executed ${act.action} on ${act.target}`)
      const tr = transition(inc, 'VERIFYING', req, 'all actions executed')
      measure(inc, 'auto') // the worker verifies right after an execution
      return { incident_id: inc.incident_id, status: inc.status, event: ev, transitions: [tr], replayed: false }
    }

    if (method === 'POST' && seg[2] === 'verification') {
      requirePerm(req, 'verify')
      if (inc.status !== 'VERIFYING') invalidTransition(inc, 'VERIFY')
      const m = measure(inc, 'manual') // the body's `recovered` is only a claim; the measurement decides
      return { incident_id: inc.incident_id, status: inc.status, event: m.ev, transitions: m.transitions, recovered: m.status === 'RECOVERED' }
    }

    if (method === 'POST' && seg[2] === 'closure') {
      requirePerm(req, 'close')
      if (inc.status !== 'VERIFYING') invalidTransition(inc, 'CLOSE')
      if (!inc.verification?.recovered) {
        event(inc.incident_id, 'action_refused', req.actor, req.role, 'closure refused: no passed verification on record')
        throw new ApiError(409, {
          error: 'VERIFICATION_MISSING',
          message: 'A verification that the indicator recovered must be recorded before closing. The incident stays VERIFYING',
          detail: { incident_id: inc.incident_id, current_status: inc.status, next_step: 'POST /incidents/{id}/verification with recovered=true', prior_state_retained: true },
        })
      }
      const p = body as ClosurePayload
      if (!p.recovery?.trim()) throw new ApiError(400, { error: 'INVALID_INPUT', message: 'recovery summary is required', detail: { field: 'recovery' } })
      inc.closure = { recovery: p.recovery, budget_consumed_percent: p.budget_consumed_percent ?? 1.6, closed_by: req.actor, incident_id: inc.incident_id }
      inc.closed_at = new Date().toISOString()
      const ev = event(inc.incident_id, 'incident_resolved', req.actor, req.role, `${p.recovery} (budget consumed: ${p.budget_consumed_percent ?? 1.6}%)`)
      const tr = transition(inc, 'RESOLVED', req, 'human closure')
      return { incident_id: inc.incident_id, status: inc.status, event: ev, transitions: [tr] }
    }

    if (method === 'POST' && seg[2] === 'escalation') {
      requirePerm(req, 'escalate')
      if (!['PLANNING', 'EXECUTING', 'VERIFYING'].includes(inc.status)) invalidTransition(inc, 'ESCALATE')
      const p = body as ReasonPayload
      if (!p.reason?.trim()) throw new ApiError(400, { error: 'INVALID_INPUT', message: 'reason is required', detail: { field: 'reason' } })
      const ev = event(inc.incident_id, 'incident_escalated', req.actor, req.role, p.reason)
      const tr = transition(inc, 'ESCALATED', req, p.reason)
      return { incident_id: inc.incident_id, status: inc.status, event: ev, transitions: [tr] }
    }

    if (method === 'POST' && seg[2] === 'resume') {
      requirePerm(req, 'resume')
      if (inc.status !== 'ESCALATED') invalidTransition(inc, 'RESUME')
      const p = body as ReasonPayload
      if (!p.reason?.trim()) throw new ApiError(400, { error: 'INVALID_INPUT', message: 'reason is required', detail: { field: 'reason' } })
      const ev = event(inc.incident_id, 'incident_resumed', req.actor, req.role, p.reason)
      const tr = transition(inc, 'PLANNING', req, p.reason)
      return { incident_id: inc.incident_id, status: inc.status, event: ev, transitions: [tr] }
    }

    if (method === 'POST' && seg[2] === 'reopen') {
      requirePerm(req, 'reopen')
      if (inc.status !== 'RESOLVED') invalidTransition(inc, 'REOPEN')
      const p = body as ReasonPayload
      if (!p.reason?.trim()) throw new ApiError(400, { error: 'INVALID_INPUT', message: 'reason is required', detail: { field: 'reason' } })
      inc.closed_at = null
      inc.verification = null
      const ev = event(inc.incident_id, 'incident_reopened', req.actor, req.role, p.reason)
      const tr = transition(inc, 'ATTRIBUTING', req, p.reason)
      return { incident_id: inc.incident_id, status: inc.status, event: ev, transitions: [tr] }
    }
  }

  if (method === 'GET' && seg[0] === 'history' && seg[1]) return { entity_id: seg[1], events: history.get(seg[1]) ?? [] }
  throw new ApiError(404, { error: 'UNKNOWN_REFERENCE', message: `mock has no route for ${method} ${path}`, detail: null })
}

export const mockTransport = (req: Req): Promise<unknown> => route(req).then(delay)
