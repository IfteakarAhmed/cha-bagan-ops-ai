import { useState } from 'react'
import { api } from '../../api'
import { usePoll } from '../../hooks/usePoll'
import { bst } from '../../lib/time'
import { Card } from '../ui/Card'
import { ErrorNote } from '../ui/ErrorNote'
import { Filters, type IncidentFilters } from './Filters'
import { SeverityPill, StatusPill } from './Pills'

export function IncidentList({ selected, onSelect }: { selected: string | null; onSelect: (id: string) => void }) {
  const list = usePoll(() => api.incidents(), 'incidents')
  const [f, setF] = useState<IncidentFilters>({ severity: '', status: '', service: '' })
  const all = list.data ?? []
  const services = [...new Set(all.map((i) => i.service))].sort()
  const severities = [...new Set(all.map((i) => i.severity))].sort()
  const statuses = [...new Set(all.map((i) => i.status))].sort()
  const shown = all.filter((i) => (!f.severity || i.severity === f.severity) && (!f.status || i.status === f.status) && (!f.service || i.service === f.service))

  return (
    <Card title={`Incidents (${shown.length})`}>
      <Filters value={f} services={services} severities={severities} statuses={statuses} onChange={setF} />
      <div className="mt-3">
        <ErrorNote error={list.error} />
        {list.data && shown.length === 0 && (
          <p className="text-sm text-slate-400">{all.length ? 'No incident matches the filters.' : 'No incidents yet. Go to Scenario Runner and replay a scenario; its incident will appear here.'}</p>
        )}
        <ul className="space-y-2">
          {shown.map((i) => (
            <li
              key={i.incident_id}
              onClick={() => onSelect(i.incident_id)}
              className={`cursor-pointer rounded-lg border px-3.5 py-2.5 transition-all duration-150 ${
                i.incident_id === selected
                  ? 'border-sky-400/50 bg-sky-950/35 shadow-[0_0_20px_-10px_rgba(56,189,248,0.6)]'
                  : 'border-white/[0.07] bg-white/[0.02] hover:border-white/15 hover:bg-white/[0.05]'
              }`}
            >
              <div className="flex items-center gap-2">
                <SeverityPill s={i.severity} />
                <StatusPill s={i.status} />
                <span className="font-mono text-xs text-slate-400">{i.incident_id}</span>
              </div>
              <div className="mt-1 text-sm font-medium text-slate-100">{i.title ?? `${i.service} (${i.dataset_id})`}</div>
              <div className="mt-0.5 text-xs text-slate-400">
                {i.service} · opened {bst(i.opened_at)}
              </div>
            </li>
          ))}
        </ul>
      </div>
    </Card>
  )
}
