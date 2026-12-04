// In-memory stand-in for the backend. Replaying a scenario "loads" it, which creates its incident.
import type { Req } from '../api'
import { ApiError } from '../api'
import type {
  HistoryEvent,
  Incident,
  IncidentDetail,
  PipelineStage,
  ReplayResult,
  ScenarioFile,
  SloConfig,
  SloPatch,
} from '../types'
import { compute } from './compute'
import { ATTRIBUTION_VIEW_A, ATTRIBUTION_VIEW_B, DATASETS, DECISION_TIME, initialSlo, SERVICES, type MockDataset } from './data'

const STAGES = ['Collect', 'Observe', 'Correlate', 'Attribute', 'Decide', 'Remediate', 'Verify', 'Learn']
const STAGE_MS = 1200
const STOP_AFTER = 4

const slo: SloConfig = initialSlo()
const replayedAt = new Map<string, number>()
const incidents = new Map<string, IncidentDetail>()
const history = new Map<string, HistoryEvent[]>()
let nextEvent = 1

const notFound = (what: string, id: string) => new ApiError(404, { error: `unknown_${what}`, message: `${what} '${id}' was not found`, detail: { id } })
const delay = <T>(v: T) => new Promise<T>((r) => setTimeout(() => r(v), 120)).then((x) => structuredClone(x))

function event(entity: string, type: string, actor: string, role: string, note: string, at = new Date().toISOString(), extra: Partial<HistoryEvent> = {}) {
  const list = history.get(entity) ?? []
  list.push({ id: nextEvent++, type, at, actor, role, entity_id: entity, note, ...extra })
  history.set(entity, list)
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

function load(ds: MockDataset) {
  replayedAt.set(ds.dataset_id, Date.now())
  if (incidents.has(ds.incident_id)) return
  const a = ds.scenario === 'A'
  incidents.set(ds.incident_id, {
    id: ds.incident_id,
    title: a ? 'payments-api failing: ledger-service connection pool collapsed' : 'payments-api canary route failing',
    service: ds.service,
    dataset_id: ds.dataset_id,
    severity: a ? 'SEV-1' : 'SEV-3',
    status: a ? 'ATTRIBUTING' : 'DETECTED',
    detected_at: '2026-12-02T20:00:30Z',
    updated_at: DECISION_TIME,
    severity_reason: a
      ? '14.2% user-visible error rate at the edge (142× burn) on the payment path; budget consumed within 5 minutes'
      : 'only canary traffic fails; stable user-visible rate is inside the objective',
  })
  const who = 'system'
  event(ds.incident_id, 'incident_detected', who, 'platform', `anomaly first observed on ${ds.service}`, '2026-12-02T20:00:30Z')
  event(ds.incident_id, 'indicator_computed', who, 'platform', 'indicator, exclusions and burn rate computed', DECISION_TIME)
  if (a) event(ds.incident_id, 'cause_attributed', who, 'platform', 'DestinationRule/ledger-service maxConnections 200 → 20 (a41f9c2); 4 evidence links', DECISION_TIME)
  event(ds.incident_id, 'severity_changed', who, 'platform', `severity set to ${a ? 'SEV-1' : 'SEV-3'}`, DECISION_TIME, { before: null, after: a ? 'SEV-1' : 'SEV-3' })
}

const byDataset = (id: string) => DATASETS.find((d) => d.dataset_id === id || d.scenario === id)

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
      throw new ApiError(400, { error: 'invalid_value', message: `objective must be between 0 and 1 (exclusive), got ${p.objective}`, detail: { field: 'objective' } })
    }
    target.objective = p.objective
    target.error_budget_fraction = 1 - p.objective
  }
  if (p.window_days !== undefined) target.window_days = p.window_days
  if (p.long_window_assumption) slo.long_window_assumption = p.long_window_assumption
  for (const [id, enabled] of Object.entries(p.exclusions ?? {})) {
    const r = slo.exclusions.find((e) => e.id === id)
    if (!r) throw new ApiError(404, { error: 'unknown_exclusion', message: `exclusion '${id}' was not found`, detail: { id } })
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

async function route(req: Req): Promise<unknown> {
  const { method, path, query, body } = req
  const seg = path.split('/').filter(Boolean).map(decodeURIComponent)
  if (method === 'GET' && path === '/readyz') return { status: 'READY', profile: 'mock', checks: { database: 'UP', ai: 'UP (rules adapter, mock)' } }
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
  if (method === 'GET' && path === '/incidents') return [...incidents.values()].map(({ severity_reason: _r, ...i }): Incident => i)
  if (seg[0] === 'incidents' && seg[1]) {
    const inc = incidents.get(seg[1])
    if (!inc) throw notFound('incident', seg[1])
    if (method === 'GET' && seg.length === 2) return inc
    if (method === 'PATCH' && seg.length === 2) {
      const p = body as { severity?: string; status?: string; reason?: string }
      if (!p.reason?.trim()) throw new ApiError(400, { error: 'reason_required', message: 'a reason is required', detail: { field: 'reason' } })
      event(inc.id, p.severity ? 'severity_changed' : 'incident_escalated', 'ui', req.role, p.reason, undefined, { before: inc.severity, after: p.severity ?? p.status })
      Object.assign(inc, { severity: p.severity ?? inc.severity, status: p.status ?? inc.status, severity_reason: p.severity ? p.reason : inc.severity_reason })
      return inc
    }
  }
  if (method === 'GET' && seg[0] === 'history' && seg[1]) return { entity_id: seg[1], events: history.get(seg[1]) ?? [] }
  throw new ApiError(404, { error: 'not_found', message: `mock has no route for ${method} ${path}`, detail: null })
}

export const mockTransport = (req: Req): Promise<unknown> => route(req).then(delay)
