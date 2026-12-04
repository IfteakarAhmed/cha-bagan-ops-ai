// Mock data for VITE_USE_MOCKS=true. Scenario A and B numbers come from docs/statement.md (Appendix A/C, Section 17)
// and fixtures/corrected/scenario-A.compact.json. Shapes match origin/main backend records.
import type { AttributionView, ExclusionRule, LadderTier, ServiceEntry, SloConfig } from '../types'

export const DECISION_TIME = '2026-12-02T20:05:00Z' // 2026-12-03 02:05:00 +06:00

export interface MockDataset {
  scenario: string
  title: string
  dataset_id: string
  file: string
  total: number
  errors: number
  rules: Record<string, { removed: number; errors: number }>
  service: string
  incident_id: string
}

export const DATASETS: MockDataset[] = [
  {
    scenario: 'A',
    title: 'Connection pool collapsed',
    dataset_id: 'ds-a-corrected',
    file: 'corrected/scenario-A.compact.json',
    total: 30000,
    errors: 4260,
    rules: { 'canary-route': { removed: 0, errors: 0 }, 'mesh-local-rate-limit': { removed: 0, errors: 0 }, 'retried-attempt': { removed: 0, errors: 0 } },
    service: 'payments-api',
    incident_id: 'INC-A-0001',
  },
  {
    scenario: 'B',
    title: 'Canary is failing',
    dataset_id: 'ds-b-corrected',
    file: 'corrected/scenario-B.compact.json',
    total: 30000,
    errors: 4260,
    rules: { 'canary-route': { removed: 4242, errors: 4242 }, 'mesh-local-rate-limit': { removed: 0, errors: 0 }, 'retried-attempt': { removed: 0, errors: 0 } },
    service: 'payments-api',
    incident_id: 'INC-B-0001',
  },
  {
    scenario: 'F',
    title: 'Human emergency change (<30 min)',
    dataset_id: 'ds-f-corrected',
    file: 'corrected/scenario-F.compact.json',
    total: 30000,
    errors: 4260,
    rules: { 'canary-route': { removed: 0, errors: 0 }, 'mesh-local-rate-limit': { removed: 0, errors: 0 }, 'retried-attempt': { removed: 0, errors: 0 } },
    service: 'payments-api',
    incident_id: 'INC-F-0001',
  },
  {
    scenario: 'G',
    title: 'GitOps self-heal controller conflict',
    dataset_id: 'ds-g-corrected',
    file: 'corrected/scenario-G.compact.json',
    total: 30000,
    errors: 4260,
    rules: { 'canary-route': { removed: 0, errors: 0 }, 'mesh-local-rate-limit': { removed: 0, errors: 0 }, 'retried-attempt': { removed: 0, errors: 0 } },
    service: 'payments-api',
    incident_id: 'INC-G-0001',
  },
]

export const SERVICES: ServiceEntry[] = [
  { id: 'gateway-edge', name: 'Gateway Edge', owner: 'TEAM-PLATFORM', edge_path: true, known: true, observed_in: null },
  { id: 'payments-api', name: 'Payments API', owner: 'TEAM-PAYMENTS', edge_path: true, known: true, observed_in: null },
  { id: 'ledger-service', name: 'Ledger Service', owner: 'TEAM-LEDGER', edge_path: true, known: true, observed_in: null },
  { id: 'kyc-service', name: 'KYC Service', owner: 'TEAM-RISK', edge_path: true, known: true, observed_in: null },
  { id: 'fx-rates-service', name: 'FX Rates Service', owner: 'TEAM-PLATFORM', edge_path: true, known: true, observed_in: null },
  { id: 'fx-rates-cache', name: 'FX Rates Cache', owner: 'TEAM-PLATFORM', edge_path: false, known: true, observed_in: null },
  { id: 'settlement-service', name: 'Settlement Service', owner: 'TEAM-SETTLEMENT', edge_path: false, known: true, observed_in: null },
  { id: 'notification-service', name: 'Notification Service', owner: 'TEAM-PLATFORM', edge_path: false, known: true, observed_in: null },
]

export const RULE_TEXT: Record<string, { description: string; explain: (n: number) => string }> = {
  'canary-route': { description: 'rollout = canary', explain: (n) => `removed ${n.toLocaleString('en-US')} requests: rollout=canary` },
  'mesh-local-rate-limit': {
    description: 'rejected by the mesh local rate limiter before the application saw them (429, RL)',
    explain: (n) => `removed ${n.toLocaleString('en-US')} requests: mesh_rejected=true`,
  },
  'retried-attempt': {
    description: 'retried attempt of a request that already counts as failed',
    explain: (n) => `removed ${n.toLocaleString('en-US')} requests: attempt_number>1 after a failed original`,
  },
}

const exclusions: ExclusionRule[] = Object.entries(RULE_TEXT).map(([id, t]) => ({
  id,
  enabled: true,
  description: t.description,
  match: id === 'canary-route' ? { is_canary: true } : id === 'mesh-local-rate-limit' ? { mesh_rejected: true } : { retried_after_failure: true },
}))

export const LADDER: LadderTier[] = [
  { tier: 1, long: '1h', short: '5m', factor: 14.4, action: 'page' },
  { tier: 2, long: '6h', short: '30m', factor: 6, action: 'page' },
  { tier: 3, long: '1d', short: '2h', factor: 3, action: 'ticket' },
  { tier: 4, long: '3d', short: '6h', factor: 1, action: 'ticket' },
]

export const initialSlo = (): SloConfig => ({
  long_window_assumption: 'clean_prior',
  long_window_assumption_meaning: 'the time before the data was clean at the same request rate (Section 17 #5)',
  services: [
    {
      service: 'payments-api',
      edge_path: true,
      measured_at: 'gateway-edge',
      objective: 0.999,
      error_budget_fraction: 0.001,
      window_days: 30,
      budgeting_method: 'occurrences',
      page_threshold: 14.4,
    },
  ],
  exclusions,
  burn_rate_ladder: LADDER,
  config_file: 'config/slo.yaml (mock)',
  last_change_event_id: null,
})

export const ATTRIBUTION_VIEW_A: AttributionView = {
  incident_id: 'INC-A-0001',
  dataset_id: 'ds-a-corrected',
  scenario: 'A',
  incident_status: 'ATTRIBUTING',
  history_event: null,
  review: null,
  severity: null,
  attribution: {
    dataset_id: 'ds-a-corrected',
    status: 'ATTRIBUTED',
    processing: 'generated',
    cause_kind: 'CONFIG_CHANGE',
    symptom_service: 'payments-api',
    failure_mode: 'UPSTREAM_OVERFLOW',
    failure_mode_description: 'Upstream connection/pending queue overflow (503 UO)',
    mechanism: {
      id: 'connection-pool-overflow',
      description: 'Circuit breaker connection pool cap lowered below traffic demand',
      distinguishing_metric: { name: 'envoy_cluster_upstream_rq_pending_overflow', series_ids: ['MET-A4'], total: 4260 },
      early_signal: { name: 'envoy_cluster_upstream_cx_overflow', series_ids: ['MET-A3'], total: 4688 },
    },
    object: {
      kind: 'DestinationRule',
      name: 'ledger-service',
      subset: null,
      applies_to: 'ledger-service',
      scoped_by: null,
      edge_path: true,
      user_visible: true,
      directory_listed: true,
    },
    fields: [
      { field: 'trafficPolicy.connectionPool.tcp.maxConnections', previous_value: '200', current_value: '20', revision_id: 'CFG-014' },
      { field: 'trafficPolicy.connectionPool.http.http1MaxPendingRequests', previous_value: '1024', current_value: '10', revision_id: 'CFG-014' },
    ],
    change_event: {
      commit_sha: 'a41f9c2',
      repository: 'infra/mesh',
      path: 'destinationrules/ledger-service.yaml',
      author: 'farhana.akter@kolapata.example',
      committed_at: '2026-12-02T19:55:00Z',
      merged_at: '2026-12-02T19:55:30Z',
      synced_at: '2026-12-02T19:56:00Z',
      effective_at: '2026-12-02T19:56:00Z',
      effective_basis: 'synced_at',
      message: 'hotfix: cap ledger upstream connections during freeze',
      message_note: null,
      emergency: false,
      revision_ids: ['CFG-014'],
    },
    evidence: {
      metrics: [
        {
          id: 'MET-A3',
          what: 'envoy_cluster_upstream_cx_overflow = 4,688 (early signal)',
          stand_in: false,
          raw: {
            id: 'MET-A3',
            name: 'envoy_cluster_upstream_cx_overflow',
            labels: { cluster: 'outbound|8080||ledger-service.payments.svc.cluster.local', reporter: 'source', workload: 'payments-api' },
            window_start: '2026-12-03T02:00:00+06:00',
            window_end: '2026-12-03T02:05:00+06:00',
            value: 4688,
          },
        },
        {
          id: 'MET-A4',
          what: 'envoy_cluster_upstream_rq_pending_overflow = 4,260 (counts the 503s)',
          stand_in: false,
          raw: { id: 'MET-A4', name: 'envoy_cluster_upstream_rq_pending_overflow', window_start: '2026-12-03T02:00:00+06:00', window_end: '2026-12-03T02:05:00+06:00', value: 4260 },
        },
      ],
      logs: [
        {
          id: 'LOG-A1',
          what: 'payments-api: upstream reset reason overflow, 503 UO',
          stand_in: false,
          raw: {
            id: 'LOG-A1',
            timestamp: '2026-12-03T02:04:01+06:00',
            service: 'payments-api',
            level: 'warn',
            message: '{"lib":"envoy-proxy","msg":"upstream connect error or disconnect/reset before headers. reset reason: overflow","upstream":"ledger-service","code":503}',
            trace_id: 'tr-a01',
            response_flags: 'UO',
            upstream_cluster: 'outbound|8080||ledger-service.payments.svc.cluster.local',
            request_id: 'a-0001-7f3c',
            reporter: 'source',
          },
        },
      ],
      spans: [
        {
          id: 'SPN-A3',
          what: 'payments-api CLIENT span to ledger-service: status ERROR',
          stand_in: false,
          raw: { id: 'SPN-A3', trace_id: 'tr-a01', span_id: 'a1-cli', parent_span_id: 'a1-pay', service: 'payments-api', span_kind: 'CLIENT', status_code: 'ERROR' },
        },
      ],
    },
    ruled_out: [
      {
        candidate: 'CFG-009 / 7c21e0b',
        record_id: 'CFG-009',
        reason: 'older revision on the same object (100 → 200, 2026-11-27): it raised the pool and was in place for days before the failures began',
      },
    ],
    not_the_cause: [],
    missing_evidence: [],
    review_question: null,
    summary:
      'ledger-service connection pool was cut from 200 to 20 connections at 01:56 +06:00. payments-api overflowed it and the proxy failed fast with 503 UO: 4,260 pending-overflow events match the 4,260 edge errors.',
    decision_time: DECISION_TIME,
    notes: [],
    failing_services: ['ledger-service'],
  },
  impact: {
    service: 'payments-api',
    error_rates: null,
    retry: null,
    blast_radius: {
      scope: 'SERVICE_WIDE',
      basis: 'real call direction along edge dependency graph from ledger-service',
      services: [
        { service: 'ledger-service', role: 'origin', hops: 0, edge_path: true, via: null, limit: null },
        { service: 'payments-api', role: 'caller', hops: 1, edge_path: true, via: 'payments-api -> ledger-service', limit: null },
        { service: 'gateway-edge', role: 'caller', hops: 2, edge_path: true, via: 'gateway-edge -> payments-api -> ledger-service', limit: null },
      ],
      instances: [],
      routes: [{ route: '/v1/payments/charge', requests: 18000, errors: 4260, error_rate: 0.2367 }],
      healthy_routes: ['/v1/payments/status'],
      not_affected: [
        { service: 'kyc-service', reason: 'sibling branch: it neither calls nor is called by ledger-service' },
        { service: 'settlement-service', reason: 'not on the edge request path: no call path to ledger-service' },
      ],
      notes: [],
    },
    severity: {
      level: 'SEV-1',
      reason: '14.2% user-visible error rate at the edge (142× burn) on the payment path; budget consumed rapidly',
      factors: [{ rule: 'edge-burn-tier-1', matched: true, detail: 'observed 5m burn 142× on user-facing payment path' }],
    },
  },
}

export const ATTRIBUTION_VIEW_B: AttributionView = {
  incident_id: 'INC-B-0001',
  dataset_id: 'ds-b-corrected',
  scenario: 'B',
  incident_status: 'DETECTED',
  history_event: null,
  review: null,
  severity: null,
  attribution: {
    dataset_id: 'ds-b-corrected',
    status: 'DECLINED',
    processing: 'generated',
    cause_kind: 'CANARY_ROUTE',
    symptom_service: 'payments-api',
    failure_mode: 'CANARY_ONLY',
    failure_mode_description: 'Errors confined to active canary route',
    mechanism: null,
    object: { kind: 'VirtualService', name: 'payments-api', subset: 'canary', applies_to: 'payments-api', scoped_by: 'rollout=canary', edge_path: true, user_visible: false, directory_listed: true },
    fields: [],
    change_event: null,
    evidence: { metrics: [], logs: [], spans: [] },
    ruled_out: [],
    not_the_cause: [],
    missing_evidence: [{ kind: 'user_visible_impact', what: 'stable user-visible error rate is 0.07% (inside 99.9% objective)' }],
    review_question: 'Canary traffic fails 100% while stable traffic is healthy. Confirm canary rollback?',
    summary: 'Only canary traffic is failing (4,242 requests excluded). User-visible indicator remains inside the SLO.',
    decision_time: DECISION_TIME,
    notes: [],
    failing_services: ['payments-api'],
  },
  impact: {
    service: 'payments-api',
    error_rates: null,
    retry: null,
    blast_radius: {
      scope: 'CANARY_SUBSET',
      basis: 'confined to rollout=canary subset',
      services: [{ service: 'payments-api', role: 'origin', hops: 0, edge_path: true, via: null, limit: 'subset canary' }],
      instances: [],
      routes: [],
      healthy_routes: ['/v1/payments/charge', '/v1/payments/status'],
      not_affected: [{ service: 'ledger-service', reason: 'stable traffic is healthy; only the canary subset fails' }],
      notes: [],
    },
    severity: {
      level: 'SEV-3',
      reason: 'only canary traffic fails; stable user-visible rate is inside the objective',
      factors: [{ rule: 'canary-confined', matched: true, detail: 'stable burn 0.7× < page threshold' }],
    },
  },
}
