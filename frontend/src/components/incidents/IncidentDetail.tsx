import { useState } from 'react'
import { api } from '../../api'
import { RemediationCard } from './RemediationCard'
import { AgentPanel } from '../agent/AgentPanel'
import { GuidedView } from '../guided/GuidedView'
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

const VIEW_KEY = 'incidentView'

export function IncidentDetail({ id }: { id: string }) {
  const [view, setViewState] = useState<'guided' | 'expert'>(() => (localStorage.getItem(VIEW_KEY) === 'expert' ? 'expert' : 'guided'))
  const setView = (v: 'guided' | 'expert') => {
    localStorage.setItem(VIEW_KEY, v)
    setViewState(v)
  }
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

  const toggle = (
    <div className="flex justify-end">
      <div className="inline-flex overflow-hidden rounded-lg border border-white/15 text-xs" role="group" aria-label="View">
        {(['guided', 'expert'] as const).map((v) => (
          <button
            key={v}
            type="button"
            onClick={() => setView(v)}
            aria-pressed={view === v}
            className={`px-3 py-1.5 font-medium ${view === v ? 'bg-sky-600 text-white' : 'bg-white/[0.04] text-slate-300 hover:bg-white/10'}`}
          >
            {v === 'guided' ? 'Guided view' : 'Expert view'}
          </button>
        ))}
      </div>
    </div>
  )

  if (view === 'guided') {
    return (
      <div className="space-y-3">
        {toggle}
        <ErrorNote error={inc.error ?? timeline.error} />
        <GuidedView incident={i} events={events} onUpdated={refreshAll} />
      </div>
    )
  }

  return (
    <div className="space-y-4">
      {toggle}
      <NextStepBanner incident={i} events={events} />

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

      <AgentPanel incident={i} events={events} onUpdated={refreshAll} />

      <PlanPanel incident={i} onUpdated={refreshAll} />
      <RemediationCard incident={i} />

      <LifecycleActions incident={i} events={events} onUpdated={refreshAll} />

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
