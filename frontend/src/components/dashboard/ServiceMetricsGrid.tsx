import { burn, num, pct } from '../../lib/time'
import type { IndicatorResponse, ServiceEntry, SloConfig } from '../../types'
import { Badge } from '../ui/Badge'
import { Card } from '../ui/Card'

interface Props {
  services: ServiceEntry[]
  slo: SloConfig | null
  indicator: IndicatorResponse | null
  stale?: boolean
}

export function ServiceMetricsGrid({ services, slo, indicator, stale }: Props) {
  if (services.length === 0) {
    return (
      <Card title="Per-service telemetry">
        <p className="text-sm text-slate-400">No services returned by /services.</p>
      </Card>
    )
  }

  const sloByService = new Map((slo?.services ?? []).map((s) => [s.service, s]))
  const indByService = new Map((indicator?.services ?? []).map((s) => [s.service, s]))

  return (
    <Card
      title={`Per-service telemetry (${services.length})`}
      aside={
        indicator ? (
          <span className="font-mono text-xs text-slate-400">
            dataset: {indicator.dataset_id} · assumption: {indicator.long_window_assumption}
          </span>
        ) : (
          <span className="text-xs text-slate-400">no dataset loaded yet</span>
        )
      }
    >
      <div className={`grid gap-4 md:grid-cols-2 xl:grid-cols-3 transition-opacity ${stale ? 'opacity-60' : ''}`}>
        {services.map((svc) => {
          const svcSlo = sloByService.get(svc.id)
          const svcInd = indByService.get(svc.id)
          const r = svcInd?.indicator ?? null
          const uv = r?.user_visible ?? null
          const ladder = r?.ladder ?? null
          const activeEval = ladder
            ? ladder.decision.assumption_used === 'extrapolate'
              ? ladder.extrapolate
              : ladder.clean_prior
            : null
          const topTier = activeEval?.tiers.find((t) => t.fires) ?? activeEval?.tiers[0] ?? null

          const reqPerSec = r && uv && r.window_seconds > 0 ? uv.total / r.window_seconds : null
          const missingReason =
            svcInd?.reason ??
            (svc.edge_path === false
              ? 'off edge path: reported on internal metrics'
              : !indicator
                ? 'no scenario replayed yet'
                : 'no indicator returned for this service')

          return (
            <article key={svc.id} className="flex flex-col justify-between rounded-xl border border-white/[0.08] bg-white/[0.025] p-4">
              <div>
                <div className="flex flex-wrap items-center justify-between gap-2">
                  <div className="font-mono text-sm font-semibold text-slate-100">{svc.id}</div>
                  <div className="flex items-center gap-1.5">
                    {svc.edge_path === true ? (
                      <Badge tone="info">edge</Badge>
                    ) : svc.edge_path === false ? (
                      <Badge>off-edge</Badge>
                    ) : (
                      <Badge tone="warn">unknown</Badge>
                    )}
                    {ladder?.decision.fires && (
                      <Badge tone="bad" glow>
                        ⛔ firing
                      </Badge>
                    )}
                  </div>
                </div>
                <div className="mt-0.5 text-xs text-slate-400">
                  {svc.owner ?? 'no owner'}
                  {svcSlo ? ` · SLO ${pct(svcSlo.objective, 2)} (${svcSlo.window_days}d)` : ''}
                </div>

                {r && uv ? (
                  <div className="mt-3 space-y-3">
                    <dl className="grid grid-cols-2 gap-2.5 text-xs">
                      <div className="rounded-lg border border-white/[0.06] bg-slate-950/50 p-2">
                        <dt className="text-slate-400">Request rate</dt>
                        <dd className="mt-0.5 font-mono text-sm font-semibold text-slate-100">
                          {reqPerSec !== null ? `${reqPerSec.toFixed(1)} req/s` : 'n/a'}
                        </dd>
                        {reqPerSec === null && <div className="text-[11px] text-slate-500">window duration missing</div>}
                      </div>

                      <div className="rounded-lg border border-white/[0.06] bg-slate-950/50 p-2">
                        <dt className="text-slate-400">User-visible error</dt>
                        <dd className={`mt-0.5 font-mono text-sm font-semibold ${uv.error_rate > (1 - r.objective) ? 'text-rose-300' : 'text-emerald-300'}`}>
                          {pct(uv.error_rate, 3)}
                        </dd>
                        <div className="font-mono text-[11px] text-slate-400">
                          {num(uv.errors)} / {num(uv.total)}
                        </div>
                      </div>

                      <div className="rounded-lg border border-white/[0.06] bg-slate-950/50 p-2">
                        <dt className="text-slate-400">Burn rate</dt>
                        <dd className="mt-0.5 font-mono text-sm font-semibold text-slate-100">{burn(uv.burn_rate)}</dd>
                        <div className="font-mono text-[11px] text-slate-400">
                          {topTier
                            ? `${topTier.long_window} ${burn(topTier.long_burn)} · ${topTier.short_window} ${burn(topTier.short_burn)}`
                            : 'windows n/a'}
                        </div>
                      </div>

                      <div className="rounded-lg border border-white/[0.06] bg-slate-950/50 p-2">
                        <dt className="text-slate-400">Budget left</dt>
                        <dd className="mt-0.5 font-mono text-sm font-semibold text-slate-100">
                          {r.budget?.supported ? pct(r.budget.remaining_fraction, 2) : 'n/a'}
                        </dd>
                        <div className="text-[11px] text-slate-400">
                          {r.budget ? (r.budget.supported ? `${r.budget.window_days}d ${r.budget.method}` : r.budget.basis) : 'budget n/a'}
                        </div>
                      </div>
                    </dl>

                    {r.requests?.rules && r.requests.rules.length > 0 && (
                      <div className="border-t border-white/[0.06] pt-2">
                        <div className="mb-1 text-[11px] font-semibold uppercase tracking-wider text-slate-400">Excluded per rule</div>
                        <ul className="space-y-1 font-mono text-xs text-slate-300">
                          {r.requests.rules.map((rule) => (
                            <li key={rule.rule} className="flex items-center justify-between gap-2">
                              <span className="truncate">
                                {rule.rule}
                                {!rule.applied && <span className="ml-1 text-slate-500">(off)</span>}
                              </span>
                              <span className={rule.removed > 0 ? 'text-amber-300' : 'text-slate-400'}>{num(rule.removed)}</span>
                            </li>
                          ))}
                        </ul>
                      </div>
                    )}
                  </div>
                ) : (
                  <div className="mt-3 rounded-lg border border-white/[0.06] bg-slate-950/40 p-3 text-xs">
                    <div className="font-mono text-slate-300">metrics: n/a</div>
                    <p className="mt-1 text-slate-400">{missingReason}</p>
                  </div>
                )}
              </div>
            </article>
          )
        })}
      </div>
    </Card>
  )
}
