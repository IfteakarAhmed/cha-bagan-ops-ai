import type { BlastRadiusData } from '../../types'
import { pct } from '../../lib/time'
import { Badge } from '../ui/Badge'
import { Card } from '../ui/Card'

export function BlastRadius({ data, isMock }: { data: BlastRadiusData | null | undefined; isMock?: boolean }) {
  return (
    <Card
      title="Blast radius"
      aside={
        <div className="flex items-center gap-2">
          {data?.scope && <Badge tone="info">{data.scope}</Badge>}
          {isMock && <Badge tone="warn">mock</Badge>}
        </div>
      }
    >
      {!data || data.services.length === 0 ? (
        <p className="text-sm text-slate-500">No affected services recorded.</p>
      ) : (
        <div className="space-y-3">
          {data.basis && <p className="text-xs text-slate-500">{data.basis}</p>}
          <ul className="space-y-2">
            {data.services.map((b) => (
              <li key={b.service} className="text-sm">
                <span className="font-mono text-slate-100">{b.service}</span>{' '}
                <span className="text-xs text-slate-500">
                  · {b.role} · hops {b.hops}
                  {b.edge_path ? ' · edge path' : ''}
                  {b.limit ? ` · ${b.limit}` : ''}
                </span>
                {b.via && <div className="font-mono text-xs text-slate-400">{b.via}</div>}
              </li>
            ))}
          </ul>
          {(data.routes ?? []).length > 0 && (
            <div className="border-t border-slate-800 pt-2">
              <div className="mb-1 text-xs font-semibold uppercase tracking-wider text-slate-500">Affected routes</div>
              <ul className="space-y-1 font-mono text-xs text-slate-300">
                {(data.routes ?? []).map((r) => (
                  <li key={r.route}>
                    {r.route}: {r.errors.toLocaleString('en-US')}/{r.requests.toLocaleString('en-US')} ({pct(r.error_rate, 2)})
                  </li>
                ))}
              </ul>
            </div>
          )}
          {(data.not_affected ?? []).length > 0 && (
            <div className="border-t border-slate-800 pt-2">
              <div className="mb-1 text-xs font-semibold uppercase tracking-wider text-slate-500">Not affected</div>
              <ul className="space-y-1 text-xs text-slate-400">
                {(data.not_affected ?? []).map((n) => (
                  <li key={n.service}>
                    <span className="font-mono text-slate-300">{n.service}</span>: {n.reason}
                  </li>
                ))}
              </ul>
            </div>
          )}
        </div>
      )}
    </Card>
  )
}
