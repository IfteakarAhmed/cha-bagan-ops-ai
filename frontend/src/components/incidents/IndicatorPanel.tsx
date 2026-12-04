import type { SliResult } from '../../types'
import { burn, num, pct } from '../../lib/time'
import { Badge } from '../ui/Badge'
import { Card } from '../ui/Card'
import { Stat } from '../ui/Stat'
import { ExclusionTable } from './ExclusionTable'
import { TierTable } from './TierTable'

export function IndicatorPanel({ r, reading }: { r: SliResult; reading: string }) {
  const uv = r.user_visible
  const ladder = r.ladder
  return (
    <div className="space-y-4">
      <Card title="Indicator" aside={<span className="text-xs text-slate-500">{reading}</span>}>
        <div className="grid grid-cols-2 gap-4 md:grid-cols-4">
          <Stat label="User-visible success rate" value={pct(uv.sli, 2)} hint={`${num(uv.errors)} failed of ${num(uv.total)} · objective ${pct(r.objective, 2)}`} />
          <Stat label="Burn rate (observed 5 min)" value={burn(uv.burn_rate)} hint={`error rate ${pct(uv.error_rate, 2)}`} />
          <Stat
            label="Error budget left"
            value={r.budget?.supported ? pct(r.budget.remaining_fraction, 2) : 'n/a'}
            hint={r.budget ? `${r.budget.window_days}-day window, ${r.budget.method}` : undefined}
          />
          <Stat
            label="Decision"
            value={ladder ? ladder.decision.fires ? <Badge tone="bad">fires · tier {ladder.decision.firing_tiers.join(', ')}</Badge> : <Badge>no tier fires</Badge> : 'n/a'}
            hint={ladder ? `assumption: ${ladder.decision.assumption_used}` : undefined}
          />
        </div>
        {r.budget && <p className="mt-3 text-xs text-slate-500">{r.budget.basis}</p>}
        {ladder && <p className="mt-1 text-xs text-slate-400">{ladder.decision.explanation}</p>}
      </Card>

      {ladder && (
        <Card title="Burn-rate ladder: long + short window together">
          <div className="grid gap-3 xl:grid-cols-[1fr_1fr_14rem]">
            <TierTable ev={ladder.clean_prior} active={ladder.decision.assumption_used === 'clean_prior'} />
            <TierTable ev={ladder.extrapolate} active={ladder.decision.assumption_used === 'extrapolate'} />
            <div className="rounded border border-slate-800 p-3">
              <div className="text-xs text-slate-500">Single window ({ladder.single_window.window}) for comparison</div>
              <div className="mt-1 font-mono text-lg text-slate-100">{burn(ladder.single_window.burn_rate)}</div>
              <div className="text-xs text-slate-400">error rate {pct(ladder.single_window.error_rate, 2)}</div>
              <div className="mt-2 text-xs text-slate-400">
                A single-window alert would exceed tier {ladder.single_window.tiers_exceeded.length ? ladder.single_window.tiers_exceeded.join(', ') : 'none'}.
              </div>
              <div className="mt-2 text-xs text-slate-500">{ladder.single_window.note}</div>
            </div>
          </div>
        </Card>
      )}

      <Card title="Exclusions" aside={<span className="text-xs text-slate-500">{num(r.requests.raw?.total ?? 0)} raw requests, {num(r.requests.raw?.errors ?? 0)} raw errors</span>}>
        <ExclusionTable path={r.requests} visible={uv} />
      </Card>
    </div>
  )
}
