import { burn, pct } from '../../lib/time'
import type { Reading } from '../../lib/guided'
import { Badge } from '../ui/Badge'

function Pair({ label, before, after }: { label: string; before: string; after: string }) {
  return (
    <div className="rounded-xl border border-white/[0.08] bg-slate-950/50 p-4">
      <div className="text-xs font-semibold uppercase tracking-wider text-slate-400">{label}</div>
      <div className="mt-2 flex flex-wrap items-baseline gap-3">
        <span className="font-mono text-3xl font-bold text-rose-300" title="Before the fix">{before}</span>
        <span className="text-2xl text-slate-500">→</span>
        <span className="font-mono text-3xl font-bold text-emerald-300" title="After the fix">{after}</span>
      </div>
    </div>
  )
}

export function BeforeAfter({ before, after, simulated }: { before: Reading; after: Reading; simulated: boolean }) {
  const na = 'not reported'
  return (
    <div className="space-y-2">
      <div className="flex items-center gap-2 text-xs text-slate-400">
        <span>Before the fix → after the fix</span>
        {simulated && (
          <Badge tone="warn" title="method=simulated: these numbers come from the simulated cluster, not live traffic">
            simulated
          </Badge>
        )}
      </div>
      <div className="grid gap-3 sm:grid-cols-2">
        <Pair label="Burn rate" before={before.burn !== undefined ? burn(before.burn) : na} after={after.burn !== undefined ? burn(after.burn) : na} />
        <Pair label="Error rate" before={before.errorRate !== undefined ? pct(before.errorRate, 2) : na} after={after.errorRate !== undefined ? pct(after.errorRate, 2) : na} />
      </div>
    </div>
  )
}
