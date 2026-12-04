// In-memory stand-in for the backend matching docs/API-CONTRACT.md (slice A6).
import type { Req } from '../api'
import { ApiError } from '../api'
import type {
  ApprovalPayload,
  ClosurePayload,
  ExecuteActionPayload,
  HistoryEvent,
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
// Mock agent state (assumed contract, see types.ts): per-incident autonomy and the global kill switch.
const autonomy = new Map<string, string>()
const agentState = { killSwitch: false }
const DEFAULT_LEVEL = 'L1'
const LEVELS = ['L0', 'L1', 'L2', 'L3']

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
    autonomy_level: autonomy.get(inc.incident_id) ?? DEFAULT_LEVEL,
  }
}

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

// Mock of POST /incidents/{id}/agent/run: the agent reads evidence, proposes a plan through the same path a human uses,
// and the safety chain decides. It never executes in the mock (every mock plan is held or refused).
async function agentRun(inc: IncidentDetail, req: Req) {
  requirePerm(req, 'plan')
  if (agentState.killSwitch)
    throw new ApiError(409, { error: 'KILL_SWITCH_ON', message: 'The kill switch is on, so the agent is held at L0 and will not run', detail: { incident_id: inc.incident_id, autonomy_level: 'L0' } })
  const level = autonomy.get(inc.incident_id) ?? DEFAULT_LEVEL
  if (level === 'L0')
    throw new ApiError(409, { error: 'AUTONOMY_TOO_LOW', message: 'At L0 the agent can only read and explain. Raise the level to L1 or higher to let it propose a plan', detail: { incident_id: inc.incident_id, autonomy_level: level } })
  await new Promise((r) => setTimeout(r, 900))
  const sli = hydrateDetail(inc).indicator?.services?.[0]?.indicator?.user_visible
  const obj = inc.attribution?.generated?.object
  const r = proposePlan(inc, { actor: 'auto-agent', role: 'auto_agent' })
  const act = r.plan.actions[0]
  const burnTxt = sli?.burn_rate !== undefined && sli.burn_rate !== null ? `burn ${sli.burn_rate.toFixed(1)}x` : 'burn rate not reported'
  const held = r.holds[0]
  const refused = r.refusals[0]
  const steps = [
    { index: 1, tool: 'query_metrics', outcome: 'ok', reasoning_summary: `Read the user-visible indicator for ${inc.service}: ${burnTxt}.`, duration_ms: 41 },
    { index: 2, tool: 'list_changes', outcome: 'ok', reasoning_summary: obj ? `Found the change behind the attribution on ${obj.kind}/${obj.name}.` : 'No recorded change was named in the attribution.', duration_ms: 58 },
    { index: 3, tool: 'propose_plan', outcome: 'ok', reasoning_summary: `Chose ${act?.action ?? 'a step'} on ${act?.target ?? 'the target'} from the recovery ladder.`, duration_ms: 112 },
    refused
      ? { index: 4, tool: 'safety_chain', outcome: 'refused', guardrail: `policy: ${refused.guard}`, reasoning_summary: refused.reason, duration_ms: 9 }
      : held
        ? { index: 4, tool: 'safety_chain', outcome: 'held', guardrail: `policy: ${held.held_by[0]}`, reasoning_summary: `Held by ${held.held_by.join(', ')}. A person must approve.`, duration_ms: 9 }
        : { index: 4, tool: 'safety_chain', outcome: 'ok', reasoning_summary: 'Every guard passed.', duration_ms: 9 },
    { index: 5, tool: 'apply_simulated_action', outcome: 'skipped', reasoning_summary: level === 'L3' ? 'Not run: the safety chain did not allow it.' : `Not run: the agent only proposes at ${level}. It acts on its own only at L3.`, duration_ms: 0 },
  ]
  const what = refused
    ? `I read the metrics and recent changes, then proposed ${r.plan_id}: ${act?.action} on ${act?.target}.\nThe safety chain refused it at ${refused.guard}: ${refused.reason}\nThe incident is escalated to a person. I did not run anything.`
    : held
      ? `I read the metrics and recent changes, then proposed ${r.plan_id}: ${act?.action} on ${act?.target}.\nThe safety chain held it for human approval because ${held.held_by[0]}. I did not run anything; the incident now waits for an approver.`
      : `I read the metrics and recent changes, then proposed ${r.plan_id}: ${act?.action} on ${act?.target}. Every guard passed.`
  return { incident_id: inc.incident_id, status: inc.status, what_i_did: what, steps, plan_id: r.plan_id, autonomy_level: level }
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
  if (method === 'GET' && path === '/scenarios') return { fixtures_dir: 'fixtures/ (mock)', scenarios: scenarios() }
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

  if (method === 'GET' && path === '/agent/status')
    return { adapter: 'rules', label: 'Rules engine, no language model', model: null, breaker: 'closed', last_error: null, kill_switch: agentState.killSwitch, autonomy_default: DEFAULT_LEVEL }
  if (method === 'POST' && path === '/agent/kill-switch') {
    requirePerm(req, 'agent_control')
    const p = body as { enabled?: boolean; reason?: string }
    if (typeof p.enabled !== 'boolean') throw new ApiError(400, { error: 'INVALID_INPUT', message: 'enabled must be true or false', detail: { field: 'enabled' } })
    agentState.killSwitch = p.enabled
    for (const inc of incidents.values()) event(inc.incident_id, 'kill_switch_changed', req.actor, req.role, `kill switch ${p.enabled ? 'ON: every incident drops to L0' : 'off'}${p.reason ? `: ${p.reason}` : ''}`)
    return { kill_switch: agentState.killSwitch }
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
      requirePerm(req, 'agent_control')
      const p = body as { level?: string; reason?: string }
      if (!p.level || !LEVELS.includes(p.level))
        throw new ApiError(400, { error: 'INVALID_INPUT', message: 'level must be one of L0, L1, L2, L3', detail: { field: 'level', allowed: LEVELS } })
      const previous = autonomy.get(inc.incident_id) ?? DEFAULT_LEVEL
      autonomy.set(inc.incident_id, p.level)
      const ev = event(inc.incident_id, 'autonomy_changed', req.actor, req.role, `autonomy ${previous} -> ${p.level}${p.reason ? `: ${p.reason}` : ''}`, undefined, { before: previous, after: p.level })
      return { incident_id: inc.incident_id, autonomy_level: p.level, previous, event: ev }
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
