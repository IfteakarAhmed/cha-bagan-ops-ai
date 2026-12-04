import type { HistoryEvent } from '../../types'
import { bst } from '../../lib/time'
import { Card } from '../ui/Card'

export function HistoryTimeline({ events }: { events: HistoryEvent[] }) {
  return (
    <Card title="History">
      {events.length === 0 && <p className="text-sm text-slate-400">No history recorded.</p>}
      <ol className="space-y-3 border-l border-slate-700 pl-4">
        {events.map((e) => (
          <li key={e.id} className="relative">
            <span className="absolute -left-[21px] top-1.5 h-2 w-2 rounded-full bg-sky-400 shadow-[0_0_8px_rgba(56,189,248,0.7)]" />
            <div className="flex flex-wrap items-baseline gap-2">
              <span className="font-mono text-sm text-slate-100">{e.type}</span>
              <span className="text-xs text-slate-400">
                {bst(e.at)} · {e.actor} ({e.role})
              </span>
            </div>
            <div className="text-xs text-slate-300">{e.note}</div>
            {(e.before !== undefined && e.before !== null) || (e.after !== undefined && e.after !== null) ? (
              <div className="font-mono text-xs text-slate-400">
                {JSON.stringify(e.before ?? null)} → {JSON.stringify(e.after ?? null)}
              </div>
            ) : null}
          </li>
        ))}
      </ol>
    </Card>
  )
}
