import { api } from '../../api'
import { usePoll } from '../../hooks/usePoll'
import { bst } from '../../lib/time'
import { Card } from '../ui/Card'
import { ErrorNote } from '../ui/ErrorNote'
import { AttributionCard } from './AttributionCard'
import { BlastRadius } from './BlastRadius'
import { HistoryTimeline } from './HistoryTimeline'
import { IndicatorPanel } from './IndicatorPanel'
import { LifecycleActions } from './LifecycleActions'
import { NextStepBanner } from './NextStepBanner'
import { SeverityPill, StatusPill } from './Pills'
import { PlanPanel } from './PlanPanel'

export function IncidentDetail({ id }: { id: string }) {
  const inc = usePoll(() => api.incident(id), `inc:${id}`)
  const timeline = usePoll(() => api.timeline(id), `tl:${id}`)

  const i = inc.data
  if (!i) return <ErrorNote error={inc.error} />

  const sli =
    i.indicator?.services?.find((s) => s.service === i.service) ??
    i.indicator?.services?.find((s) => s.indicator !== null)
  const events = timeline.data?.events ?? i.history ?? []

  function refreshAll() {
    inc.refresh()
    timeline.refresh()
  }

  return (
    <div className="space-y-4">
      <NextStepBanner incident={i} />

      <Card>
        <div className="flex flex-wrap items-center gap-2">
          <SeverityPill s={i.severity} />
          <StatusPill s={i.status} />
          <span className="font-mono text-xs text-slate-400">{i.incident_id}</span>
          {i.severity_set_by && <span className="text-xs text-slate-400">· severity by {i.severity_set_by}</span>}
        </div>
        <h1 className="mt-2 text-lg font-semibold text-slate-50">{i.title ?? `${i.service} (${i.dataset_id})`}</h1>
        {i.severity_reason && (
          <p className="mt-1 text-sm text-slate-300">
            <span className="text-slate-400">Severity reason: </span>
            {i.severity_reason}
          </p>
        )}
        <p className="mt-1 text-xs text-slate-400">
          opened {bst(i.opened_at)} · updated {bst(i.updated_at)}
          {i.closed_at ? ` · closed ${bst(i.closed_at)}` : ''}
        </p>
      </Card>

      <ErrorNote error={inc.error ?? timeline.error} />

      <PlanPanel incident={i} onUpdated={refreshAll} />

      <LifecycleActions incident={i} onUpdated={refreshAll} />

      {sli?.indicator ? (
        <IndicatorPanel r={sli.indicator} reading={i.indicator?.reading ?? ''} />
      ) : (
        <Card title="Indicator">
          <p className="text-sm text-slate-400">{i.indicator?.reason ?? sli?.reason ?? 'Indicator not available.'}</p>
        </Card>
      )}

      <AttributionCard a={i.attribution?.generated ?? null} datasetId={i.dataset_id} error={null} />

      <div className="grid gap-4 lg:grid-cols-2">
        <BlastRadius data={i.blast_radius} />
        <HistoryTimeline events={events} />
      </div>
    </div>
  )
}
