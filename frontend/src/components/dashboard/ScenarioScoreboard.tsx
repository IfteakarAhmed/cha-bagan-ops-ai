import { bst } from '../../lib/time'
import type { Incident, ScenarioFile } from '../../types'
import { Badge } from '../ui/Badge'
import { Card } from '../ui/Card'
import { SeverityPill, StatusPill } from '../incidents/Pills'

interface Props {
  scenarios: ScenarioFile[]
  incidents: Incident[]
  onOpenIncident: (incidentId: string) => void
  stale?: boolean
}

export function ScenarioScoreboard({ scenarios, incidents, onOpenIncident, stale }: Props) {
  const byDataset = new Map(incidents.map((i) => [i.dataset_id, i]))
  const byScenario = new Map(incidents.filter((i) => i.scenario).map((i) => [i.scenario!, i]))

  return (
    <Card
      title={`Scenario scoreboard (${scenarios.length})`}
      aside={<span className="text-xs text-slate-400">{scenarios.filter((s) => s.loaded).length} loaded · click a run tile to inspect</span>}
    >
      {scenarios.length === 0 ? (
        <p className="text-sm text-slate-400">No scenarios returned by /scenarios.</p>
      ) : (
        <div className={`grid gap-3 sm:grid-cols-2 lg:grid-cols-3 xl:grid-cols-4 transition-opacity ${stale ? 'opacity-60' : ''}`}>
          {scenarios.map((s) => {
            const inc = byDataset.get(s.dataset_id) ?? (s.scenario ? byScenario.get(s.scenario) : undefined)
            const clickable = !!inc
            return (
              <div
                key={s.path}
                onClick={clickable ? () => onOpenIncident(inc.incident_id) : undefined}
                className={`rounded-xl border p-3.5 transition-all duration-150 ${
                  clickable
                    ? 'cursor-pointer border-sky-400/35 bg-sky-950/20 hover:border-sky-400/70 hover:bg-sky-950/35'
                    : 'border-white/[0.07] bg-white/[0.02]'
                }`}
              >
                <div className="flex items-center justify-between gap-2">
                  <span className="font-mono text-sm font-bold text-sky-300">{s.scenario ?? s.dataset_id}</span>
                  {inc ? (
                    <div className="flex items-center gap-1.5">
                      <SeverityPill s={inc.severity} />
                      <StatusPill s={inc.status} />
                    </div>
                  ) : (
                    <Badge tone="neutral">○ not run</Badge>
                  )}
                </div>
                <div className="mt-1.5 truncate text-sm font-medium text-slate-100" title={s.title ?? s.path}>
                  {s.title ?? s.path}
                </div>
                <div className="mt-1.5 text-xs text-slate-400">
                  {s.loaded ? (
                    <span className="text-emerald-300">
                      ✓ loaded{s.last_replayed_at ? ` · ${bst(s.last_replayed_at)}` : ''}
                    </span>
                  ) : (
                    <span>○ not replayed</span>
                  )}
                </div>
                {inc && (
                  <div className="mt-1 font-mono text-[11px] text-slate-400">
                    {inc.incident_id} · {inc.service}
                  </div>
                )}
              </div>
            )
          })}
        </div>
      )}
    </Card>
  )
}
