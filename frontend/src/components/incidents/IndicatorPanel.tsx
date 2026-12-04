import type { SliResult } from '../../types'
import { burn, num, pct } from '../../lib/time'
import { Badge } from '../ui/Badge'
import { Card } from '../ui/Card'
import { Stat } from '../ui/Stat'
import { BurnRateGauge } from './BurnRateGauge'
import { ExclusionTable } from './ExclusionTable'
import { TierTable } from './TierTable'

export function IndicatorPanel({ r, reading }: { r: SliResult; reading: string }) {
  const uv = r.user_visible
  const ladder = r.ladder
  const activeEval = ladder ? (ladder.decision.assumption_used === 'extrapolate' ? ladder.extrapolate : ladder.clean_prior) : null

  return (
    <div className="space-y-4">
      <Card title="Indicator" aside={<span className="text-xs text-slate-400">{reading}</span>}>
        <div className="grid gap-4 xl:grid-cols-[17rem_1fr]">
          <BurnRateGauge
            burnRate={uv.burn_rate}
            tiers={activeEval?.tiers ?? []}
            firing={ladder?.decision.fires ?? false}
            windowLabel={ladder?.single_window.window}
          />
          <div className="flex flex-col justify-between gap-3">
            <div className="grid grid-cols-2 gap-3 sm:grid-cols-2">
              <Stat label="User-visible success rate" value={pct(uv.sli, 2)} hint={`${num(uv.errors)} failed of ${num(uv.total)} · objective ${pct(r.objective, 2)}`} />
              <Stat label="Burn rate (observed)" value={burn(uv.burn_rate)} hint={`error rate ${pct(uv.error_rate, 2)}`} />
              <Stat
                label="Error budget left"
                value={r.budget?.supported ? pct(r.budget.remaining_fraction, 2) : 'n/a'}
                hint={r.budget ? `${r.budget.window_days}-day window, ${r.budget.method}` : undefined}
              />
              <Stat
                label="Decision"
                value={
                  ladder ? (
                    ladder.decision.fires ? (
                      <Badge tone="bad" glow>
                        fires · tier {ladder.decision.firing_tiers.join(', ')}
                      </Badge>
                    ) : (
                      <Badge>no tier fires</Badge>
                    )
                  ) : (
                    'n/a'
                  )
                }
                hint={ladder ? `assumption: ${ladder.decision.assumption_used}` : undefined}
              />
            </div>
            <div className="space-y-1 text-xs">
              {r.budget && <p className="text-slate-400">{r.budget.basis}</p>}
              {ladder && <p className="text-slate-300">{ladder.decision.explanation}</p>}
            </div>
          </div>
        </div>
      </Card>

      {ladder && (
        <Card title="Burn-rate ladder: long + short window together">
          <div className="grid gap-3 xl:grid-cols-2">
            <TierTable ev={ladder.clean_prior} active={ladder.decision.assumption_used === 'clean_prior'} />
            <TierTable ev={ladder.extrapolate} active={ladder.decision.assumption_used === 'extrapolate'} />
          </div>
          <div className="mt-3 flex flex-wrap items-center gap-x-8 gap-y-1 rounded-lg border border-white/[0.07] bg-white/[0.025] px-4 py-3 text-xs">
            <span className="text-slate-400">Single window ({ladder.single_window.window}) for comparison</span>
            <span className="font-mono text-lg font-semibold text-slate-100">{burn(ladder.single_window.burn_rate)}</span>
            <span className="text-slate-300">error rate {pct(ladder.single_window.error_rate, 2)}</span>
            <span className="text-slate-300">
              a single-window alert would exceed tier {ladder.single_window.tiers_exceeded.length ? ladder.single_window.tiers_exceeded.join(', ') : 'none'}
            </span>
            <span className="text-slate-400">{ladder.single_window.note}</span>
          </div>
        </Card>
      )}

      <Card title="Exclusions" aside={<span className="text-xs text-slate-400">{num(r.requests.raw?.total ?? 0)} raw requests, {num(r.requests.raw?.errors ?? 0)} raw errors</span>}>
        <ExclusionTable path={r.requests} visible={uv} />
      </Card>
    </div>
  )
}
