// API types matching docs/API-CONTRACT.md (slice A6) and earlier slices.
// Backend Jackson uses SNAKE_CASE everywhere; timestamps are UTC ISO-8601 (displayed in BST +06:00).

export const ROLES = [
  'SRE on call',
  'Platform engineer',
  'Service owner',
  'Engineering manager',
  'auto-agent',
] as const
export type Role = (typeof ROLES)[number]

export interface ApiErrorBody {
  error: string
  message: string
  detail?: unknown
}

export interface Readyz {
  status?: string
  profile?: string
  execution?: string
  mode?: string
  checks?: Record<string, string | undefined>
}

// ---- services / SLO ----
export interface ServiceEntry {
  id: string
  name: string | null
  owner: string | null
  edge_path: boolean | null
  known: boolean
  observed_in: string[] | null
}
export interface ServicesResponse {
  dataset_id: string | null
  directory_source: string
  services: ServiceEntry[]
}

export type LongWindowAssumption = 'clean_prior' | 'extrapolate'

export interface ServiceSlo {
  service: string
  edge_path: boolean
  measured_at: string
  objective: number
  error_budget_fraction: number
  window_days: number
  budgeting_method: string
  page_threshold: number | null
}
export interface ExclusionRule {
  id: string
  enabled: boolean
  description: string
  match: Record<string, unknown>
}
export interface LadderTier {
  tier: number
  long: string
  short: string
  factor: number
  action: string
}
export interface SloConfig {
  long_window_assumption: LongWindowAssumption
  long_window_assumption_meaning: string
  services: ServiceSlo[]
  exclusions: ExclusionRule[]
  burn_rate_ladder: LadderTier[]
  config_file?: string
  last_change_event_id: number | null
}
export interface SloPatch {
  service?: string
  objective?: number
  window_days?: number
  budgeting_method?: string
  exclusions?: Record<string, boolean>
  long_window_assumption?: LongWindowAssumption
}
export interface Recomputed {
  dataset_id: string
  scenario: string
  service: string
  objective: number
  user_visible: Indicator
  budget_remaining_fraction: number | null
  decision: Decision | null
  history_event_id: number
}
export interface SloPutResponse extends SloConfig {
  recomputed: Recomputed[]
}

// ---- indicator (SliResult) ----
export interface Indicator {
  errors: number
  total: number
  error_rate: number
  sli: number
  burn_rate: number
}
export interface RuleResult {
  rule: string
  applied: boolean
  description: string
  removed: number
  removed_errors: number
  explanation: string
  without_rule: Indicator
}
export interface PathResult {
  path: string
  available: boolean
  note: string | null
  raw: Indicator | null
  rules: RuleResult[]
  removed_total: number
  user_visible: Indicator | null
  absent_series: string[]
}
export interface Budget {
  supported: boolean
  method: string
  objective: number
  window_days: number
  allowed_failures: number
  consumed_failures: number
  consumed_fraction: number
  remaining_failures: number
  remaining_fraction: number
  exhausted: boolean
  basis: string
}
export interface TierEval {
  tier: number
  long_window: string
  short_window: string
  factor: number
  action: string
  long_burn: number
  short_burn: number
  long_exceeds: boolean
  short_exceeds: boolean
  fires: boolean
}
export interface AssumptionEval {
  assumption: LongWindowAssumption
  meaning: string
  tiers: TierEval[]
  firing_tiers: number[]
}
export interface SingleWindow {
  window: string
  error_rate: number
  burn_rate: number
  tiers_exceeded: number[]
  note: string
}
export interface Decision {
  assumption_used: LongWindowAssumption
  fires: boolean
  firing_tiers: number[]
  action: string | null
  explanation: string
}
export interface LadderResult {
  extrapolate: AssumptionEval
  clean_prior: AssumptionEval
  single_window: SingleWindow
  decision: Decision
}
export interface SliResult {
  service: string
  objective: number
  window_days: number
  budgeting_method: string
  window_seconds: number
  primary_path: string
  user_visible: Indicator
  requests: PathResult
  metrics: PathResult
  budget: Budget | null
  ladder: LadderResult | null
  notes: string[]
}
export interface ServiceIndicator {
  service: string
  edge_path: boolean
  indicator: SliResult | null
  reason: string | null
}
export interface IndicatorResponse {
  dataset_id: string
  scenario: string
  reading: string
  decision_time: string
  window_start: string
  window_end: string
  long_window_assumption: LongWindowAssumption
  services: ServiceIndicator[]
}

// ---- scenarios ----
export type StageStatus = 'pending' | 'running' | 'done' | 'ended' | 'failed'
export interface PipelineStage {
  name: string
  status: StageStatus
  reason?: string | null
}
export interface PipelineRun {
  stages: PipelineStage[]
  end_reason: string | null
}
export interface ScenarioFile {
  path: string
  dataset_id: string
  replayable: boolean
  scenario?: string
  title?: string
  requirements?: string[]
  expected_counts?: Record<string, number>
  loaded: boolean
  loaded_counts?: Record<string, number>
  last_replayed_at?: string | null
  pipeline?: PipelineRun | null
}
export interface ScenariosResponse {
  fixtures_dir: string
  scenarios: ScenarioFile[]
}
export interface ReplayResult {
  dataset_id: string
  file: string
  scenario: string
  title: string
  reading: string
  format: string
  status: string
  reason: string | null
  counts: Record<string, number>
  duplicates_dropped: Record<string, number>
  flags: Record<string, number>
  unknown_services: string[]
  directory_source: string
  window_start: string
  window_end: string
  now: string
}

// ---- attribution (R2) ----
export interface MetricRef {
  name: string
  series_ids: string[]
  total: number
}
export interface MechanismRef {
  id: string
  description: string
  distinguishing_metric: MetricRef | null
  early_signal: MetricRef | null
}
export interface CauseObject {
  kind: string
  name: string
  subset?: string | null
  applies_to?: string | null
  scoped_by?: string | null
  edge_path?: boolean | null
  user_visible?: boolean
  directory_listed?: boolean
}
export interface FieldChange {
  field: string
  previous_value: string | null
  current_value: string | null
  revision_id: string | null
}
export interface ChangeEventRef {
  commit_sha: string
  repository: string | null
  path: string | null
  author: string | null
  committed_at: string | null
  merged_at: string | null
  synced_at: string | null
  effective_at: string | null
  effective_basis: string | null
  message: string | null
  message_note: string | null
  emergency: boolean
  revision_ids: string[]
}
export interface EvidenceRef {
  id: string
  what: string
  stand_in: boolean
  raw?: unknown
}
export interface AttributionEvidence {
  metrics?: EvidenceRef[]
  logs?: EvidenceRef[]
  spans?: EvidenceRef[]
}
export interface RuledOut {
  candidate: string
  reason: string
  record_id: string | null
}
export interface NotTheCause {
  entity: string
  reason: string
}
export interface MissingEvidence {
  kind: string
  what: string
}
export interface Attribution {
  dataset_id?: string
  status: string
  processing?: string
  cause_kind: string | null
  symptom_service?: string | null
  failure_mode?: string | null
  failure_mode_description?: string | null
  mechanism?: MechanismRef | null
  object: CauseObject | null
  fields?: FieldChange[]
  change_event?: ChangeEventRef | null
  evidence?: AttributionEvidence
  ruled_out?: RuledOut[]
  not_the_cause?: NotTheCause[]
  missing_evidence?: MissingEvidence[]
  review_question?: string | null
  summary?: string
  decision_time?: string | null
  notes?: string[]
  failing_services?: string[]
}

// ---- impact (R3) ----
export interface AffectedService {
  service: string
  role: string
  hops: number
  edge_path: boolean | null
  via?: string | null
  limit?: string | null
}
export interface AffectedRoute {
  route: string
  requests: number
  errors: number
  error_rate: number
}
export interface NotAffected {
  service: string
  reason: string
}
export interface BlastRadiusData {
  scope: string
  basis: string
  services: AffectedService[]
  instances?: string[]
  routes?: AffectedRoute[]
  healthy_routes?: string[]
  not_affected?: NotAffected[]
  notes?: string[]
}
export interface SeverityFactor {
  rule: string
  matched: boolean
  detail: string
}
export interface SeverityInfo {
  level: string
  reason: string
  factors: SeverityFactor[]
}
export interface ErrorRates {
  internal: Indicator | null
  user_visible: Indicator | null
  path: string | null
  note: string | null
}
export interface RetryAmplification {
  available: boolean
  note: string | null
  attempts_sent: number
  retries: number
  retries_succeeded: number
  user_visible_failures: number
  failed_attempts: number
  failed_attempt_rate: number
  attempts_per_failed_request: number
  load_amplification: number
  formulas: string[]
}
export interface Impact {
  service: string
  error_rates: ErrorRates | null
  retry: RetryAmplification | null
  blast_radius: BlastRadiusData | null
  severity: SeverityInfo | null
}
export interface AttributionView {
  incident_id: string
  dataset_id: string
  scenario: string
  incident_status: string
  attribution: Attribution
  history_event: Record<string, unknown> | null
  review: Record<string, unknown> | null
  impact: Impact | null
  severity: Record<string, unknown> | null
}

// ---- incidents, lifecycle, history (slice A6, docs/API-CONTRACT.md) ----
export const SEVERITIES = ['SEV-1', 'SEV-2', 'SEV-3', 'UNATTRIBUTED'] as const
export const HUMAN_SEVERITIES = ['SEV-1', 'SEV-2', 'SEV-3'] as const
export const STATUSES = [
  'DETECTED',
  'ATTRIBUTING',
  'ATTRIBUTED',
  'NEEDS_REVIEW',
  'PLANNING',
  'AWAITING_APPROVAL',
  'EXECUTING',
  'VERIFYING',
  'RESOLVED',
  'ESCALATED',
] as const
export type IncidentStatus = (typeof STATUSES)[number]

export interface Incident {
  incident_id: string
  title: string | null
  scenario: string | null
  service: string
  dataset_id: string
  status: string
  severity: string
  severity_reason: string | null
  severity_set_by: string | null
  opened_at: string
  opened_by: string | null
  updated_at: string
  closed_at: string | null
  /** Per-incident autonomy level, when the backend reports it (agent branch). */
  autonomy_level?: string | null
}

export interface LadderConsidered {
  rung: string
  level: string
  outcome: 'chosen' | 'skipped' | 'not_reached' | string
  reason: string | null
}
export interface LadderInfo {
  chosen: string | null
  level?: string | null
  reason?: string | null
  considered: LadderConsidered[]
}
export interface GuardVerdict {
  guard: string
  outcome: 'PASS' | 'HOLD' | 'REFUSE' | string
  reason: string
  evidence?: Record<string, unknown> | null
}
export interface ActionGate {
  outcome: 'allowed' | 'held' | 'refused' | string
  held_by: string | null
  refused_by: string | null
  verdicts: GuardVerdict[]
}
export interface PlanHold {
  action_id: string
  held_by: string[]
  reasons: string[]
}
export interface PlanRefusal {
  action_id?: string
  guard: string
  outcome?: string
  reason: string
  kind?: string
  evidence?: Record<string, unknown> | null
}
export type PlanVerdict = 'allowed' | 'held_for_approval' | 'refused_and_escalated' | 'escalated' | string

export interface PlanAction {
  action_id: string
  action: string
  target: string
  requires_approval: boolean
  ladder_level?: string | null
  reason?: string | null
  idempotency_class?: string | null
  reversible?: boolean
  reversibility?: string | null
  blast_radius?: string | null
  safety_class?: string | null
  autonomy_required?: string | null
  arguments?: Record<string, unknown> | null
  gate?: ActionGate | null
  approval: string
  executed: boolean
}
export interface PlanRecord {
  plan_id: string
  summary: string
  proposed_by?: string | null
  proposed_at?: string | null
  verdict?: PlanVerdict | null
  ladder?: LadderInfo | null
  holds?: PlanHold[]
  refusals?: PlanRefusal[]
  approver_roles?: string[]
  actions: PlanAction[]
}
export interface PlanResponse extends CommandResponse {
  plan_id: string
  verdict: PlanVerdict
  approval_required_for?: string[]
  approver_roles?: string[]
  plan?: PlanRecord
  ladder?: LadderInfo | null
  gate?: (ActionGate & { action_id: string })[]
  holds?: PlanHold[]
  refusals?: PlanRefusal[]
}
export interface VerificationRecord {
  recovered: boolean
  reason: string | null
  indicator?: Record<string, unknown> | null
  incident_id?: string
  note?: string
}
export interface ClosureRecord {
  recovery: string
  budget_consumed_percent: number
  closed_by?: string | null
  verification_event_id?: number | null
  incident_id?: string
  note?: string
}
export interface IncidentAttributionBlock {
  generated: Attribution | null
  generated_event_id: number | null
  review: Record<string, unknown> | null
}
export interface IncidentIndicatorBlock {
  available: boolean
  reason?: string | null
  reading?: string
  services?: ServiceIndicator[]
}
export interface HistoryEvent {
  id: number
  seq?: number
  type: string
  at: string
  actor: string
  role: string
  entity_id: string
  note: string
  before?: unknown
  after?: unknown
  idempotency_key?: string | null
  payload?: unknown
}
export interface HistoryResponse {
  entity_id: string
  events: HistoryEvent[]
}

export interface IncidentDetail extends Incident {
  blast_radius: BlastRadiusData | null
  verification: VerificationRecord | null
  closure: ClosureRecord | null
  attribution: IncidentAttributionBlock | null
  plans: PlanRecord[]
  indicator: IncidentIndicatorBlock | null
  history: HistoryEvent[]
}

// ---- command payloads ----
export interface IncidentPatch {
  severity?: string
  status?: string
  reason: string
}
export interface ApprovalPayload {
  plan_id: string
  decision: 'approve' | 'reject'
  action_id?: string
  reason?: string
}
export interface ExecuteActionPayload {
  plan_id: string
  action_id: string
  action: string
  target: string
  idempotency_key: string
}
export interface VerificationPayload {
  /** Optional claim; the platform's own measurement decides. */
  recovered?: boolean
  reason?: string
  indicator?: Record<string, unknown>
}
export interface ClosurePayload {
  recovery: string
  /** Omit to let the backend compute it. */
  budget_consumed_percent?: number
}
export interface ReasonPayload {
  reason: string
}
export interface CommandResponse {
  incident_id: string
  status: string
  event?: { id: number; type: string; actor: string; role: string; at: string }
  transitions?: { from: string; to: string }[]
  replayed?: boolean
  [key: string]: unknown
}

// ---- agent (ASSUMED CONTRACT) ----
// The agent endpoints are not on main yet: GET /agent/status, POST /incidents/{id}/agent/run, PUT /incidents/{id}/autonomy
// and POST /agent/kill-switch all return 404 today (checked with curl). These shapes follow docs/statement.md section 20 and
// docs/PROMPTS-1.md (C1: status shows adapter, breaker state, last error). Everything is optional and parsed defensively in
// lib/agent.ts, so a differently named field degrades to "not reported" instead of breaking the page. Re-check with curl when
// the agent branch lands.
export type AutonomyLevel = 'L0' | 'L1' | 'L2' | 'L3'
export interface AgentStatus {
  /** rules | llm | fault */
  adapter?: string | null
  /** Honest human-readable label, e.g. "Rules engine, no language model". Preferred when present. */
  label?: string | null
  model?: string | null
  /** closed | open | half_open: the circuit breaker in front of the model */
  breaker?: string | null
  last_error?: string | null
  kill_switch?: boolean
  autonomy_default?: string | null
}
export interface AgentStep {
  index?: number
  tool?: string | null
  /** Reasoning summary for the step (never raw chain of thought). */
  reasoning_summary?: string | null
  summary?: string | null
  /** ok | rejected | held | refused ... */
  outcome?: string | null
  guardrail?: string | null
  duration_ms?: number | null
  tokens?: number | null
  result?: unknown
}
export interface AgentRunResult {
  incident_id: string
  status?: string
  what_i_did: string
  steps?: AgentStep[]
  plan_id?: string | null
  stopped_by?: string | null
  autonomy_level?: string | null
  [key: string]: unknown
}
export interface AutonomyResponse {
  incident_id: string
  autonomy_level: string
  previous?: string | null
  [key: string]: unknown
}
export interface KillSwitchResponse {
  kill_switch: boolean
  [key: string]: unknown
}
