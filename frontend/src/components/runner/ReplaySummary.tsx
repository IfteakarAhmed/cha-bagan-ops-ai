import type { ReplayResult } from '../../types'
import { bst, num } from '../../lib/time'
import { Badge } from '../ui/Badge'

export function ReplaySummary({ r }: { r: ReplayResult }) {
  return (
    <div className="mt-4 rounded border border-slate-800 bg-slate-950/50 p-3 text-sm">
      <div className="flex flex-wrap items-center gap-2">
        <Badge tone={r.status === 'loaded' ? 'good' : 'bad'}>{r.status}</Badge>
        <span className="text-slate-300">{r.title}</span>
        <span className="text-slate-500">· decision time {bst(r.now)}</span>
      </div>
      {r.reason && <p className="mt-2 text-amber-300">Reason: {r.reason}</p>}
      <p className="mt-2 font-mono text-xs text-slate-400">
        {Object.entries(r.counts)
          .map(([k, v]) => `${k}: ${num(v)}`)
          .join(' · ')}
      </p>
      {r.unknown_services.length > 0 && <p className="mt-1 text-xs text-amber-300">Unknown services (manual review): {r.unknown_services.join(', ')}</p>}
    </div>
  )
}
