import type { Recomputed } from '../../types'
import { burn, num, pct } from '../../lib/time'
import { Badge } from '../ui/Badge'
import { Card } from '../ui/Card'

export function RecomputeResult({ rows }: { rows: Recomputed[] }) {
  return (
    <Card title="Recomputed from stored data (no re-ingest)">
      {rows.length === 0 && <p className="text-sm text-slate-500">No dataset is loaded. Replay a scenario to see a recompute.</p>}
      {rows.length > 0 && (
        <table className="w-full text-xs">
          <thead className="text-left text-slate-500">
            <tr>
              <th className="py-1">Scenario</th>
              <th>Service</th>
              <th>Objective</th>
              <th className="text-right">User-visible</th>
              <th className="text-right">Burn</th>
              <th className="text-right">Budget left</th>
              <th className="text-right">Decision</th>
            </tr>
          </thead>
          <tbody className="font-mono text-slate-300">
            {rows.map((r) => (
              <tr key={r.history_event_id} className="border-t border-slate-800">
                <td className="py-1.5">{r.scenario}</td>
                <td>{r.service}</td>
                <td>{pct(r.objective, 2)}</td>
                <td className="text-right">
                  {pct(r.user_visible.sli, 2)} ({num(r.user_visible.errors)}/{num(r.user_visible.total)})
                </td>
                <td className="text-right">{burn(r.user_visible.burn_rate)}</td>
                <td className="text-right">{r.budget_remaining_fraction === null ? 'n/a' : pct(r.budget_remaining_fraction, 2)}</td>
                <td className="text-right">{r.decision?.fires ? <Badge tone="bad">fires · tier {r.decision.firing_tiers.join(', ')}</Badge> : <Badge>no tier fires</Badge>}</td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
    </Card>
  )
}
