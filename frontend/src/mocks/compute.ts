// Recomputes an indicator from stored dataset counts and the current SLO config, the way R1 does.
import type { Indicator, RuleResult, SliResult, SloConfig, TierEval, AssumptionEval, LongWindowAssumption } from '../types'
import { RULE_TEXT, type MockDataset } from './data'

const DATA_SPAN_S = 300

const ind = (errors: number, total: number, objective: number): Indicator => {
  const rate = total > 0 ? errors / total : 0
  return { errors, total, error_rate: rate, sli: 1 - rate, burn_rate: rate / (1 - objective) }
}

const seconds = (w: string): number => {
  const n = parseInt(w, 10)
  return w.endsWith('d') ? n * 86400 : w.endsWith('h') ? n * 3600 : n * 60
}

function tiers(cfg: SloConfig, uv: Indicator, a: LongWindowAssumption): AssumptionEval {
  const obj = cfg.services[0].objective
  const diluted = (w: string) => (a === 'extrapolate' ? uv.error_rate : (uv.error_rate * Math.min(DATA_SPAN_S, seconds(w))) / seconds(w))
  const list: TierEval[] = cfg.burn_rate_ladder.map((t) => {
    const longBurn = diluted(t.long) / (1 - obj)
    const shortBurn = diluted(t.short) / (1 - obj)
    const longExceeds = longBurn >= t.factor
    const shortExceeds = shortBurn >= t.factor
    return {
      tier: t.tier,
      long_window: t.long,
      short_window: t.short,
      factor: t.factor,
      action: t.action,
      long_burn: longBurn,
      short_burn: shortBurn,
      long_exceeds: longExceeds,
      short_exceeds: shortExceeds,
      fires: longExceeds && shortExceeds,
    }
  })
  return {
    assumption: a,
    meaning:
      a === 'extrapolate'
        ? 'the observed rate is held over the whole long window (Part I, Appendix C)'
        : 'the time before the data was clean at the same request rate (Section 17 #5)',
    tiers: list,
    firing_tiers: list.filter((t) => t.fires).map((t) => t.tier),
  }
}

export function compute(ds: MockDataset, cfg: SloConfig): SliResult {
  const slo = cfg.services[0]
  const obj = slo.objective
  const enabled = new Set(cfg.exclusions.filter((e) => e.enabled).map((e) => e.id))
  const raw = ind(ds.errors, ds.total, obj)
  const sum = (skip?: string) =>
    Object.entries(ds.rules)
      .filter(([id]) => enabled.has(id) && id !== skip)
      .reduce((a, [, r]) => ({ n: a.n + r.removed, e: a.e + r.errors }), { n: 0, e: 0 })
  const all = sum()
  const uv = ind(ds.errors - all.e, ds.total - all.n, obj)
  const rules: RuleResult[] = Object.entries(ds.rules).map(([id, r]) => {
    const without = sum(id)
    return {
      rule: id,
      applied: enabled.has(id),
      description: RULE_TEXT[id].description,
      removed: r.removed,
      removed_errors: r.errors,
      explanation: RULE_TEXT[id].explain(r.removed),
      without_rule: enabled.has(id) ? ind(ds.errors - without.e, ds.total - without.n, obj) : uv,
    }
  })
  const allowed = (1 - obj) * (uv.total / DATA_SPAN_S) * slo.window_days * 86400
  const consumed = uv.errors
  const extrapolate = tiers(cfg, uv, 'extrapolate')
  const cleanPrior = tiers(cfg, uv, 'clean_prior')
  const used = cfg.long_window_assumption === 'extrapolate' ? extrapolate : cleanPrior
  const top = cfg.burn_rate_ladder.find((t) => used.firing_tiers.includes(t.tier))
  const path = { available: true, note: null, absent_series: [] as string[] }
  return {
    service: slo.service,
    objective: obj,
    window_days: slo.window_days,
    budgeting_method: slo.budgeting_method,
    window_seconds: DATA_SPAN_S,
    primary_path: 'requests',
    user_visible: uv,
    requests: { ...path, path: 'requests', raw, rules, removed_total: all.n, user_visible: uv },
    metrics: { ...path, path: 'metrics', raw, rules, removed_total: all.n, user_visible: uv },
    budget: {
      supported: true,
      method: slo.budgeting_method,
      objective: obj,
      window_days: slo.window_days,
      allowed_failures: allowed,
      consumed_failures: consumed,
      consumed_fraction: consumed / allowed,
      remaining_failures: Math.max(0, allowed - consumed),
      remaining_fraction: Math.max(0, 1 - consumed / allowed),
      exhausted: consumed >= allowed,
      basis: `${uv.total.toLocaleString('en-US')} user-visible requests in ${DATA_SPAN_S} s assumed to continue for ${slo.window_days} days; only failures inside the data count as consumed`,
    },
    ladder: {
      extrapolate,
      clean_prior: cleanPrior,
      single_window: {
        window: '5m',
        error_rate: uv.error_rate,
        burn_rate: uv.burn_rate,
        tiers_exceeded: cfg.burn_rate_ladder.filter((t) => uv.burn_rate >= t.factor).map((t) => t.tier),
        note: 'the one window the data really covers, as a single-window alert would see it',
      },
      decision: {
        assumption_used: cfg.long_window_assumption,
        fires: used.firing_tiers.length > 0,
        firing_tiers: used.firing_tiers,
        action: top?.action ?? null,
        explanation: used.firing_tiers.length
          ? `tier ${used.firing_tiers.join(', ')} fire under ${cfg.long_window_assumption}: long and short windows burn together`
          : `no tier fires under ${cfg.long_window_assumption}: no long window burns above its threshold together with its short window`,
      },
    },
    notes: [],
  }
}
