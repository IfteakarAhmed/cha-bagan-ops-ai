// Mock data for VITE_USE_MOCKS=true. Scenario A and B numbers come from docs/statement.md (Appendix A/C, Section 17)
// and fixtures/corrected/scenario-A.compact.json. Not used when the real API is on.
import type { Attribution, ExclusionRule, LadderTier, SloConfig } from '../types'

export const DECISION_TIME = '2026-12-02T20:05:00Z' // 2026-12-03 02:05:00 +06:00

export interface MockDataset {
  scenario: string
  title: string
  dataset_id: string
  file: string
  total: number
  errors: number
  /** What each exclusion would remove from the raw population (requests, of which failed). */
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

export const ATTRIBUTION_A: Attribution = {
  incident_id: 'INC-A-0001',
  state: 'generated',
  cause_kind: 'config_change',
  object: 'DestinationRule/ledger-service',
  changes: [
    { field: 'trafficPolicy.connectionPool.tcp.maxConnections', old: '200', new: '20' },
    { field: 'trafficPolicy.connectionPool.http.http1MaxPendingRequests', old: '1024', new: '10' },
  ],
  commit: {
    sha: 'a41f9c2',
    author: 'farhana.akter@kolapata.example',
    message: 'hotfix: cap ledger upstream connections during freeze',
    committed_at: '2026-12-02T19:55:00Z',
    merged_at: '2026-12-02T19:55:30Z',
    synced_at: '2026-12-02T19:56:00Z',
  },
  narrative:
    'ledger-service connection pool was cut from 200 to 20 connections at 01:56 +06:00. payments-api overflowed it and the proxy failed fast with 503 UO: 4,260 pending-overflow events match the 4,260 edge errors.',
  evidence: [
    {
      id: 'MET-A3',
      kind: 'metric',
      summary: 'envoy_cluster_upstream_cx_overflow = 4,688 (early signal)',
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
      kind: 'metric',
      summary: 'envoy_cluster_upstream_rq_pending_overflow = 4,260 (counts the 503s)',
      raw: { id: 'MET-A4', name: 'envoy_cluster_upstream_rq_pending_overflow', window_start: '2026-12-03T02:00:00+06:00', window_end: '2026-12-03T02:05:00+06:00', value: 4260 },
    },
    {
      id: 'LOG-A1',
      kind: 'log',
      summary: 'payments-api: upstream reset reason overflow, 503 UO',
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
    {
      id: 'SPN-A3',
      kind: 'span',
      summary: 'payments-api CLIENT span to ledger-service: status ERROR',
      raw: { id: 'SPN-A3', trace_id: 'tr-a01', span_id: 'a1-cli', parent_span_id: 'a1-pay', service: 'payments-api', span_kind: 'CLIENT', status_code: 'ERROR' },
    },
    {
      id: 'CFG-014',
      kind: 'change',
      summary: 'commit a41f9c2 by farhana.akter, synced 01:56 +06:00',
      raw: {
        id: 'CFG-014',
        repository: 'infra/mesh',
        path: 'destinationrules/ledger-service.yaml',
        field: 'trafficPolicy.connectionPool.tcp.maxConnections',
        previous_value: '200',
        current_value: '20',
        commit_sha: 'a41f9c2',
        committed_at: '2026-12-03T01:55:00+06:00',
        merged_at: '2026-12-03T01:55:30+06:00',
        synced_at: '2026-12-03T01:56:00+06:00',
      },
    },
  ],
  ruled_out: [
    {
      revision_id: 'CFG-009',
      commit_sha: '7c21e0b',
      reason: 'older revision on the same object (100 → 200, 2026-11-27): it raised the pool and was in place for days before the failures began',
    },
  ],
}
