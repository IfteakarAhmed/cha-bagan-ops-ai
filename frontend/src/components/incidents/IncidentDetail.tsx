import { api } from '../../api'
import { usePoll } from '../../hooks/usePoll'
import { bst } from '../../lib/time'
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
  const attr = usePoll(() => api.attribution(id).catch((e: unknown) => ({ missing: e instanceof Error ? e.message : String(e) })), id)
  const dataset = inc.data?.dataset_id ?? null
  const service = inc.data?.service
  const ind = usePoll(() => api.indicator(dataset!, service), dataset && service ? `${dataset}/${service}` : null)

  const i = inc.data
  if (!i) return <ErrorNote message={inc.error} />
  const sli = ind.data?.services.find((s) => s.service === i.service)
  const attribution = attr.data && 'incident_id' in attr.data ? attr.data : null
  const missing = attr.data && 'missing' in attr.data ? attr.data.missing : null

  return (
    <div className="space-y-4">
      <Card>
        <div className="flex flex-wrap items-center gap-2">
          <SeverityPill s={i.severity} />
          <StatusPill s={i.status} />
          <span className="font-mono text-xs text-slate-500">{i.id}</span>
        </div>
        <h1 className="mt-2 text-lg font-semibold text-slate-100">{i.title}</h1>
        <p className="mt-1 text-sm text-slate-300">
          <span className="text-slate-500">Severity reason: </span>
          {i.severity_reason}
        </p>
        <p className="mt-1 text-xs text-slate-500">
          detected {bst(i.detected_at)} · updated {bst(i.updated_at)}
        </p>
      </Card>
      <ErrorNote message={inc.error ?? ind.error} />
      {sli?.indicator ? <IndicatorPanel r={sli.indicator} reading={ind.data?.reading ?? ''} /> : <Card title="Indicator"><p className="text-sm text-slate-500">{sli?.reason ?? 'Loading…'}</p></Card>}
      <AttributionCard a={attribution} missing={missing} />
      <div className="grid gap-4 lg:grid-cols-2">
        <BlastRadius items={i.blast_radius} />
        <HistoryTimeline events={hist.data?.events ?? []} />
      </div>
    </div>
  )
}
