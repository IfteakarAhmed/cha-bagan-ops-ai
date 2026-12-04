import type { BlastItem } from '../../types'
import { Card } from '../ui/Card'

export function BlastRadius({ items }: { items: BlastItem[] }) {
  return (
    <Card title="Blast radius">
      {items.length === 0 && <p className="text-sm text-slate-500">No affected services recorded.</p>}
      <ul className="space-y-2">
        {items.map((b) => (
          <li key={b.service} className="text-sm">
            <span className="font-mono text-slate-100">{b.service}</span> <span className="text-xs text-slate-500">· {b.relation} · {b.owner ?? 'no owner'}{b.edge_path ? ' · edge path' : ''}</span>
            <div className="text-xs text-slate-400">{b.impact}</div>
          </li>
        ))}
      </ul>
    </Card>
  )
}
