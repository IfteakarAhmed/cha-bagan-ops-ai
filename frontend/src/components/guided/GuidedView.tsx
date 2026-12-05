import { useEffect, useRef, useState, type ReactNode } from 'react'
import { stepOf, verificationState } from '../../lib/guided'
import type { HistoryEvent, IncidentDetail } from '../../types'
import { AgentPanel } from '../agent/AgentPanel'
import { Card } from '../ui/Card'
import { AttributionCard } from '../incidents/AttributionCard'
import { BlastRadius } from '../incidents/BlastRadius'
import { HistoryTimeline } from '../incidents/HistoryTimeline'
import { IndicatorPanel } from '../incidents/IndicatorPanel'
import { SeverityPill } from '../incidents/Pills'
import { RemediationCard } from '../incidents/RemediationCard'
import { PlanPanel } from '../incidents/PlanPanel'
import { Stepper } from './Stepper'
import { StepCard } from './StepCard'

function Details({ title, children, open }: { title: string; children: ReactNode; open?: boolean }) {
  return (
    <details open={open} className="group rounded-xl border border-white/[0.09] bg-slate-900/40">
      <summary className="cursor-pointer select-none list-none px-5 py-3 text-sm font-medium text-slate-300 hover:text-slate-50">
        <span className="mr-2 inline-block text-slate-500 transition-transform group-open:rotate-90">▸</span>
        Show details: {title}
      </summary>
      <div className="space-y-4 border-t border-white/[0.07] p-4">{children}</div>
    </details>
  )
}

interface Props {
  incident: IncidentDetail
  events: HistoryEvent[]
  onUpdated: () => void
}

export function GuidedView({ incident: i, events, onUpdated }: Props) {
  const { index, allDone } = stepOf(i)
  const vk = verificationState(i, events).kind
  const concern = (vk === 'not_recovered' && i.status === 'PLANNING') || (vk === 'inconclusive' && i.status === 'VERIFYING')
  const top = useRef<HTMLDivElement>(null)
  // Decided once, when the page opens: re-deciding on every status change would slam the panel shut right after the agent ran.
  const [agentOpen] = useState(i.status === 'ATTRIBUTED')
  const prev = useRef(i.status)

  // When the status changes, bring the step card back into view so the next button is never off-screen.
  useEffect(() => {
    if (prev.current !== i.status) {
      prev.current = i.status
      top.current?.scrollIntoView({ behavior: 'smooth', block: 'start' })
    }
  }, [i.status])

  const sli =
    i.indicator?.services?.find((s) => s.service === i.service && s.indicator) ?? i.indicator?.services?.find((s) => s.indicator !== null)

  return (
    <div ref={top} className="scroll-mt-4 space-y-4">
      <div className="flex flex-wrap items-center gap-2">
        <SeverityPill s={i.severity} />
        <h1 className="text-lg font-semibold text-slate-50">{i.title ?? `${i.service} (${i.dataset_id})`}</h1>
        <span className="font-mono text-xs text-slate-400" title="Incident id">{i.incident_id}</span>
      </div>
      <Stepper index={index} allDone={allDone} warn={concern || i.status === 'ESCALATED' || i.status === 'NEEDS_REVIEW'} />
      <StepCard incident={i} events={events} onUpdated={onUpdated} />
      <Details title="the agent, autonomy level and kill switch" open={agentOpen}>
        <AgentPanel incident={i} events={events} onUpdated={onUpdated} />
      </Details>

      <Details title="cause and evidence">
        <AttributionCard a={i.attribution?.generated ?? null} datasetId={i.dataset_id} error={null} />
      </Details>
      {i.plans.length > 0 && (
        <Details title="plan and safety checks">
          <PlanPanel incident={i} onUpdated={onUpdated} />
        </Details>
      )}
      {(i.remediation?.pull_requests.length ?? 0) > 0 && (
        <Details title="the config change (pull request, checks, apply)" open>
          <RemediationCard incident={i} />
        </Details>
      )}
      <Details title="service health, burn rate and exclusions">
        {sli?.indicator ? (
          <IndicatorPanel r={sli.indicator} reading={i.indicator?.reading ?? ''} />
        ) : (
          <Card title="Indicator">
            <p className="text-sm text-slate-400">{i.indicator?.reason ?? sli?.reason ?? 'No health numbers are available for this incident.'}</p>
          </Card>
        )}
      </Details>
      <Details title="affected services">
        <BlastRadius data={i.blast_radius} />
      </Details>
      <Details title="history">
        <HistoryTimeline events={events} />
      </Details>
    </div>
  )
}
