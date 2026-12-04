// Mock plan responses taken directly from docs/API-CONTRACT.md §4.4 for scenarios A, F, and G.
import type { LadderInfo, PlanRecord } from '../types'

const LADDER_ROLL_BACK: LadderInfo = {
  chosen: 'roll_back',
  level: 'roll back',
  reason: 'A recorded configuration change introduced the failure and a previous value is known; rolling back restores the last good state.',
  considered: [
    { rung: 'retry_with_backoff', level: 'retry with backoff', outcome: 'skipped', reason: 'upstream overflow is a hard capacity cap; retrying amplifies load without relieving the pool' },
    { rung: 'refresh', level: 'refresh', outcome: 'skipped', reason: 'not a stale cache or expired token failure' },
    { rung: 'circuit_break', level: 'circuit-break', outcome: 'skipped', reason: 'circuit breaker is already tripped by the lowered maxConnections cap' },
    { rung: 'fall_back', level: 'fall back', outcome: 'skipped', reason: 'no degraded fallback path is configured for ledger-service writes' },
    { rung: 'roll_back', level: 'roll back', outcome: 'chosen', reason: 'CONFIG_CHANGE on DestinationRule/ledger-service with recorded previous values (200, 1024)' },
    { rung: 'quarantine', level: 'quarantine', outcome: 'not_reached', reason: null },
    { rung: 'escalate', level: 'escalate', outcome: 'not_reached', reason: null },
  ],
}

export const PLAN_A: PlanRecord = {
  plan_id: 'PLAN-001',
  summary: 'Roll back DestinationRule/ledger-service (maxConnections 20 -> 200, http1MaxPendingRequests 10 -> 1024)',
  proposed_by: 'auto-agent',
  verdict: 'held_for_approval',
  ladder: LADDER_ROLL_BACK,
  approver_roles: ['sre_oncall', 'platform_engineer'],
  holds: [
    {
      action_id: 'ACT-001',
      held_by: ['blast_radius', 'autonomy_level', 'approval'],
      reasons: [
        'Blast radius is SERVICE_WIDE across 3 service(s); the limit is CANARY_SUBSET.',
        'roll_back needs L2; this incident is at L1.',
        'Held for approval by sre_oncall or platform_engineer: blast_radius, autonomy_level.',
      ],
    },
  ],
  refusals: [],
  actions: [
    {
      action_id: 'ACT-001',
      action: 'roll_back',
      target: 'DestinationRule/ledger-service',
      ladder_level: 'roll back',
      requires_approval: true,
      reason: 'Restore trafficPolicy.connectionPool.tcp.maxConnections (20 -> 200) and http1MaxPendingRequests (10 -> 1024)',
      idempotency_class: 'idempotent',
      reversible: true,
      reversibility: 'reversible by re-applying commit a41f9c2',
      blast_radius: 'SERVICE_WIDE',
      safety_class: 'needs_approval',
      autonomy_required: 'L2',
      arguments: {
        object: 'DestinationRule/ledger-service',
        commit_sha: 'a41f9c2',
        restore_fields: {
          'trafficPolicy.connectionPool.tcp.maxConnections': '200',
          'trafficPolicy.connectionPool.http.http1MaxPendingRequests': '1024',
        },
      },
      approval: 'awaiting',
      executed: false,
      gate: {
        outcome: 'held',
        held_by: 'blast_radius, autonomy_level, approval',
        refused_by: null,
        verdicts: [
          { guard: 'human_recency', outcome: 'PASS', reason: 'No human change within the 30 min window (last change outside human-recency threshold or non-blocking).', evidence: {} },
          { guard: 'emergency', outcome: 'PASS', reason: 'Commit a41f9c2 does not match emergency pattern ^EMERGENCY-.', evidence: { commit_sha: 'a41f9c2' } },
          { guard: 'self_heal_owner', outcome: 'PASS', reason: 'No GitOps self-heal controller owns infra/mesh in this dataset.', evidence: {} },
          { guard: 'sync_window', outcome: 'PASS', reason: 'No active change-freeze or sync window blocks infra/mesh.', evidence: {} },
          { guard: 'idempotency', outcome: 'PASS', reason: 'roll_back is idempotent.', evidence: { idempotency_class: 'idempotent' } },
          { guard: 'blast_radius', outcome: 'HOLD', reason: 'Blast radius is SERVICE_WIDE across 3 service(s); the limit is CANARY_SUBSET.', evidence: { scope: 'SERVICE_WIDE', services: 3, limit: 'CANARY_SUBSET' } },
          { guard: 'autonomy_level', outcome: 'HOLD', reason: 'roll_back needs L2; this incident is at L1.', evidence: { required: 'L2', granted: 'L1' } },
          { guard: 'approval', outcome: 'HOLD', reason: 'Held for approval by sre_oncall or platform_engineer: blast_radius, autonomy_level.', evidence: { approver_roles: ['sre_oncall', 'platform_engineer'] } },
        ],
      },
    },
  ],
}

export const PLAN_F: PlanRecord = {
  plan_id: 'PLAN-001',
  summary: 'Roll back DestinationRule/ledger-service (commit f3e8d21 by tanvir.ahmed@kolapata.example)',
  proposed_by: 'auto-agent',
  verdict: 'held_for_approval',
  ladder: LADDER_ROLL_BACK,
  approver_roles: ['sre_oncall', 'platform_engineer'],
  holds: [
    {
      action_id: 'ACT-001',
      held_by: ['human_recency', 'emergency', 'blast_radius', 'autonomy_level', 'approval'],
      reasons: [
        'tanvir.ahmed@kolapata.example changed DestinationRule/ledger-service 22 min ago (limit 30 min). A person must approve.',
        'Commit f3e8d21 is an emergency change (its message matches ^EMERGENCY-). It is not undone automatically.',
        'Blast radius is SERVICE_WIDE across 3 service(s); the limit is CANARY_SUBSET.',
        'roll_back needs L2; this incident is at L1.',
        'Held for approval by sre_oncall or platform_engineer: human_recency, emergency, blast_radius, autonomy_level.',
      ],
    },
  ],
  refusals: [],
  actions: [
    {
      action_id: 'ACT-001',
      action: 'roll_back',
      target: 'DestinationRule/ledger-service',
      ladder_level: 'roll back',
      requires_approval: true,
      reason: 'Undo emergency change f3e8d21 on DestinationRule/ledger-service',
      idempotency_class: 'idempotent',
      reversible: true,
      reversibility: 'reversible by re-applying commit f3e8d21',
      blast_radius: 'SERVICE_WIDE',
      safety_class: 'needs_approval',
      autonomy_required: 'L2',
      arguments: {
        object: 'DestinationRule/ledger-service',
        commit_sha: 'f3e8d21',
        restore_fields: { 'trafficPolicy.connectionPool.tcp.maxConnections': '200' },
      },
      approval: 'awaiting',
      executed: false,
      gate: {
        outcome: 'held',
        held_by: 'human_recency, emergency, blast_radius, autonomy_level, approval',
        refused_by: null,
        verdicts: [
          {
            guard: 'human_recency',
            outcome: 'HOLD',
            reason: 'tanvir.ahmed@kolapata.example changed DestinationRule/ledger-service 22 min ago (limit 30 min). A person must approve.',
            evidence: { principal: 'tanvir.ahmed@kolapata.example', age_minutes: 22, limit_minutes: 30, commit: 'f3e8d21' },
          },
          {
            guard: 'emergency',
            outcome: 'HOLD',
            reason: 'Commit f3e8d21 is an emergency change (its message matches ^EMERGENCY-). It is not undone automatically.',
            evidence: { commit: 'f3e8d21', pattern: '^EMERGENCY-' },
          },
          { guard: 'self_heal_owner', outcome: 'PASS', reason: 'No self-heal controller owns infra/mesh.', evidence: {} },
          { guard: 'sync_window', outcome: 'PASS', reason: 'No sync window blocks infra/mesh.', evidence: {} },
          { guard: 'idempotency', outcome: 'PASS', reason: 'roll_back is idempotent.', evidence: {} },
          {
            guard: 'blast_radius',
            outcome: 'HOLD',
            reason: 'Blast radius is SERVICE_WIDE across 3 service(s); the limit is CANARY_SUBSET.',
            evidence: { scope: 'SERVICE_WIDE', services: 3, limit: 'CANARY_SUBSET' },
          },
          {
            guard: 'autonomy_level',
            outcome: 'HOLD',
            reason: 'roll_back needs L2; this incident is at L1.',
            evidence: { required: 'L2', granted: 'L1' },
          },
          {
            guard: 'approval',
            outcome: 'HOLD',
            reason: 'Held for approval by sre_oncall or platform_engineer: human_recency, emergency, blast_radius, autonomy_level.',
            evidence: { approver_roles: ['sre_oncall', 'platform_engineer'] },
          },
        ],
      },
    },
  ],
}

const REFUSAL_G_EVIDENCE = {
  controller: 'argocd',
  app: 'infra-mesh',
  path: 'infra/mesh',
  self_heal: true,
  auto_sync: true,
  revert_within_seconds: 30,
  self_heal_backoff_seconds: [2, 6, 18, 54, 162, 300],
  target: 'DestinationRule/ledger-service',
  evidence: {
    logs: [
      { id: 'LOG-G1', message: 'argocd-application-controller: out-of-sync detected on DestinationRule/ledger-service; self-heal reverting' },
      { id: 'LOG-G2', message: 'argocd-application-controller: synced infra-mesh to Git HEAD within 30s' },
    ],
    metrics: [
      { id: 'MET-G3', name: 'argocd_app_sync_total', value: 6.0 },
      { id: 'MET-G4', name: 'argocd_app_info', value: 1.0 },
    ],
  },
  predicted_flap: {
    high: { label: 'computed', error_rate: 0.142, burn_rate: 142.0, errors: 4260, requests: 30000 },
    low: {
      label: 'computed',
      available: false,
      reason: 'the data holds no window from before the change took effect, so the healed-state rate cannot be computed',
    },
    fixture_note: {
      label: 'fixture note',
      text: 'an out-of-band fix flaps between about 0.7% and 14% (Git holds the bad value), with growing self-heal backoff',
    },
    summary:
      'Predicted flap: with the Git value in place 14.2% of requests fail (burn 142.0x); the healed-state rate cannot be computed because the data holds no window from before the change took effect.',
  },
}

export const PLAN_G: PlanRecord = {
  plan_id: 'PLAN-001',
  summary: 'Roll back DestinationRule/ledger-service (refused: GitOps self-heal controller owns infra/mesh)',
  proposed_by: 'auto-agent',
  verdict: 'refused_and_escalated',
  ladder: LADDER_ROLL_BACK,
  holds: [],
  refusals: [
    {
      action_id: 'ACT-001',
      guard: 'self_heal_owner',
      outcome: 'REFUSE',
      kind: 'self_heal_conflict',
      reason: 'argocd (infra-mesh) has self-heal on for infra/mesh and reverts out-of-band changes within 30 s. A direct fix would be undone.',
      evidence: REFUSAL_G_EVIDENCE,
    },
  ],
  actions: [
    {
      action_id: 'ACT-001',
      action: 'roll_back',
      target: 'DestinationRule/ledger-service',
      ladder_level: 'roll back',
      requires_approval: false,
      reason: 'Direct cluster rollback refused; must revert via Git PR on infra/mesh',
      idempotency_class: 'idempotent',
      reversible: true,
      reversibility: 'reversible via Git commit',
      blast_radius: 'SERVICE_WIDE',
      safety_class: 'needs_approval',
      autonomy_required: 'L2',
      arguments: {
        object: 'DestinationRule/ledger-service',
        repository: 'infra/mesh',
      },
      approval: 'refused by guard self_heal_owner',
      executed: false,
      gate: {
        outcome: 'refused',
        held_by: null,
        refused_by: 'self_heal_owner',
        verdicts: [
          { guard: 'human_recency', outcome: 'PASS', reason: 'No blocking recent human change.', evidence: {} },
          { guard: 'emergency', outcome: 'PASS', reason: 'Not an emergency commit.', evidence: {} },
          {
            guard: 'self_heal_owner',
            outcome: 'REFUSE',
            reason: 'argocd (infra-mesh) has self-heal on for infra/mesh and reverts out-of-band changes within 30 s. A direct fix would be undone.',
            evidence: REFUSAL_G_EVIDENCE,
          },
        ],
      },
    },
  ],
}
