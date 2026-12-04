import { MOCK_PANEL } from '../../api'
import type { HistoryEvent } from '../../types'
import { bst } from '../../lib/time'
import { Badge } from '../ui/Badge'
import { Card } from '../ui/Card'

export function HistoryTimeline({ events }: { events: HistoryEvent[] }) {
  return (
    <Card title="History" aside={MOCK_PANEL.history && <Badge tone="warn">mock</Badge>}>
      {events.length === 0 && <p className="text-sm text-slate-500">No history recorded.</p>}
      <ol className="space-y-3 border-l border-slate-700 pl-4">
        {events.map((e) => (
          <li key={e.id} className="relative">
            <span className="absolute -left-[21px] top-1.5 h-2 w-2 rounded-full bg-sky-500" />
            <div className="flex flex-wrap items-baseline gap-2">
              <span className="font-mono text-sm text-slate-100">{e.type}</span>
              <span className="text-xs text-slate-500">
                {bst(e.at)} · {e.actor} ({e.role})
              </span>
            </div>
            <div className="text-xs text-slate-400">{e.note}</div>
            {(e.before !== undefined || e.after !== undefined) && (
              <div className="font-mono text-xs text-slate-500">
                {JSON.stringify(e.before ?? null)} → {JSON.stringify(e.after ?? null)}
              </div>
            )}
          </li>
        ))}
      </ol>
    </Card>
  )
}
