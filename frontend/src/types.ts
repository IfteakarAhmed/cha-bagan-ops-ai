// API types. Backend Jackson uses SNAKE_CASE (Section 12).
// CONFIRMED against origin/main controllers & core records:
//   /readyz, /services, /slo (GET/PUT), /scenarios, /scenarios/replay,
//   /scenarios/{id}/indicator, /scenarios/{id}/attribution, /scenarios/{id}/impact
// MOCK-ONLY (not yet on origin/main):
//   GET /incidents, GET /incidents/{id}, GET /history/{id}, ScenarioFile.pipeline, Readyz.checks.ai

export const ROLES = ['SRE on call', 'Platform engineer', 'Service owner', 'Engineering manager'] as const
export type Role = (typeof ROLES)[number]

export interface ApiErrorBody {
  error: string
  message: string
  detail?: unknown
}

export interface Readyz {
  status?: string
  profile?: string
  checks?: { database?: string; ai?: string }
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

// ---- attribution (R2, matches core/attribution/Attribution.java + AttributionService.View) ----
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
  subset: string | null
  applies_to: string | null
  scoped_by: string | null
  edge_path: boolean | null
  user_visible: boolean
  directory_listed: boolean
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
  metrics: EvidenceRef[]
  logs: EvidenceRef[]
  spans: EvidenceRef[]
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
  dataset_id: string
  status: string
  processing: string
  cause_kind: string | null
  symptom_service: string | null
  failure_mode: string | null
  failure_mode_description: string | null
  mechanism: MechanismRef | null
  object: CauseObject | null
  fields: FieldChange[]
  change_event: ChangeEventRef | null
  evidence: AttributionEvidence
  ruled_out: RuledOut[]
  not_the_cause: NotTheCause[]
  missing_evidence: MissingEvidence[]
  review_question: string | null
  summary: string
  decision_time: string | null
  notes: string[]
  failing_services: string[]
}

// ---- impact (R3, matches core/impact/Impact.java, BlastRadius.java, Severity.java) ----
export interface AffectedService {
  service: string
  role: string
  hops: number
  edge_path: boolean | null
  via: string | null
  limit: string | null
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
  instances: string[]
  routes: AffectedRoute[]
  healthy_routes: string[]
  not_affected: NotAffected[]
  notes: string[]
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

// ---- incidents & history (MOCK-ONLY until backend adds list/detail/history endpoints) ----
export const SEVERITIES = ['SEV-1', 'SEV-2', 'SEV-3', 'UNATTRIBUTED'] as const
export const STATUSES = [
  'DETECTED',
  'ATTRIBUTING',
  'NEEDS_REVIEW',
  'PLANNING',
  'EXECUTING',
  'VERIFYING',
  'RESOLVED',
  'ESCALATED',
] as const
export type IncidentStatus = (typeof STATUSES)[number]

export interface Incident {
  id: string
  title: string
  service: string
  dataset_id: string
  severity: string
  status: string
  detected_at: string
  updated_at: string
}
export interface IncidentDetail extends Incident {
  severity_reason: string
}
export interface IncidentPatch {
  severity?: string
  status?: string
  reason: string
}
export interface HistoryEvent {
  id: number
  type: string
  at: string
  actor: string
  role: string
  entity_id: string
  note: string
  before?: unknown
  after?: unknown
}
export interface HistoryResponse {
  entity_id: string
  events: HistoryEvent[]
}
