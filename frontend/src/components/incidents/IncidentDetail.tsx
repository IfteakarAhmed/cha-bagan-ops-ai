import { api, MOCK_PANEL } from '../../api'
import { usePoll } from '../../hooks/usePoll'
import { bst } from '../../lib/time'
import { Badge } from '../ui/Badge'
import { Card } from '../ui/Card'
import { ErrorNote } from '../ui/ErrorNote'
import { AttributionCard } from './AttributionCard'
import { BlastRadius } from './BlastRadius'
import { HistoryTimeline } from './HistoryTimeline'
import { IndicatorPanel } from './IndicatorPanel'
import { SeverityPill, StatusPill } from './Pills'

export function IncidentDetail({ id }: { id: string }) {
  const inc = usePoll(() => api.incident(id), id)
  const hist = usePoll(() => api.history(id), id)
  const dataset = inc.data?.dataset_id ?? null
  const service = inc.data?.service
  const ind = usePoll(() => api.indicator(dataset!, service), dataset && service ? `ind:${dataset}/${service}` : null)
  const attrView = usePoll(() => api.scenarioAttribution(dataset!), dataset ? `attr:${dataset}` : null)

  const i = inc.data
  if (!i) return <ErrorNote error={inc.error} />
  const sli = ind.data?.services.find((s) => s.service === i.service) ?? ind.data?.services.find((s) => s.indicator !== null)
  const severityLevel = attrView.data?.impact?.severity?.level ?? i.severity
  const severityReason = attrView.data?.impact?.severity?.reason ?? i.severity_reason
  const statusLabel = attrView.data?.incident_status ?? i.status
  const blast = attrView.data?.impact?.blast_radius

  return (
    <div className="space-y-4">
      <Card>
        <div className="flex flex-wrap items-center gap-2">
          <SeverityPill s={severityLevel} />
          <StatusPill s={statusLabel} />
          <span className="font-mono text-xs text-slate-500">{attrView.data?.incident_id ?? i.id}</span>
          {MOCK_PANEL.lifecycle && <Badge tone="warn">mock lifecycle</Badge>}
        </div>
        <h1 className="mt-2 text-lg font-semibold text-slate-100">{i.title}</h1>
        <p className="mt-1 text-sm text-slate-300">
          <span className="text-slate-500">Severity reason: </span>
          {severityReason}
        </p>
        <p className="mt-1 text-xs text-slate-500">
          detected {bst(i.detected_at)} · updated {bst(i.updated_at)}
        </p>
      </Card>
      <ErrorNote error={inc.error ?? ind.error} />
      {sli?.indicator ? (
        <IndicatorPanel r={sli.indicator} reading={ind.data?.reading ?? ''} />
      ) : (
        <Card title="Indicator">
          <p className="text-sm text-slate-500">{sli?.reason ?? 'Loading indicator…'}</p>
        </Card>
      )}
      <AttributionCard a={attrView.data?.attribution ?? null} error={attrView.error} />
      <div className="grid gap-4 lg:grid-cols-2">
        <BlastRadius data={blast} isMock={MOCK_PANEL.impact} />
        <HistoryTimeline events={hist.data?.events ?? []} />
      </div>
    </div>
  )
}
