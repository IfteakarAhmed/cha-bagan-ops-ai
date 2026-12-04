// API types. Bodies are snake_case (Section 12).
// CONFIRMED shapes (already on main): /readyz, /services, /slo, /scenarios, /scenarios/replay,
// /scenarios/{id}/indicator. UNCONFIRMED (written by the UI, to be checked against docs/API-CONTRACT.md
// once A6 lands): incidents, attribution, history, `pipeline` on scenarios, `ai` in /readyz.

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

// ---- incidents ----
export const SEVERITIES = ['SEV1', 'SEV2', 'SEV3', 'SEV4'] as const
export type Severity = (typeof SEVERITIES)[number]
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
  severity: Severity
  status: IncidentStatus
  detected_at: string
  updated_at: string
}
export interface BlastItem {
  service: string
  relation: string
  owner: string | null
  edge_path: boolean
  impact: string
}
export interface IncidentDetail extends Incident {
  severity_reason: string
  blast_radius: BlastItem[]
}
export interface IncidentPatch {
  severity?: Severity
  status?: IncidentStatus
  reason: string
}

export type EvidenceKind = 'metric' | 'log' | 'span' | 'change'
export interface Evidence {
  id: string
  kind: EvidenceKind
  summary: string
  raw?: unknown
}
export interface FieldChange {
  field: string
  old: string
  new: string
}
export interface CommitInfo {
  sha: string
  author: string
  message: string
  committed_at: string
  merged_at: string | null
  synced_at: string | null
}
export interface RuledOut {
  revision_id: string
  commit_sha: string
  reason: string
}
export interface Attribution {
  incident_id: string
  state: 'generated' | 'confirmed' | 'declined'
  cause_kind: string
  object: string
  changes: FieldChange[]
  commit: CommitInfo
  narrative: string
  evidence: Evidence[]
  ruled_out: RuledOut[]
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
