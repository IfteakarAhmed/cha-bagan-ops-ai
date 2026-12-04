import { useState } from 'react'
import { api } from '../../api'
import { usePoll } from '../../hooks/usePoll'
import { ErrorNote } from '../ui/ErrorNote'
import { PlatformHealthStrip } from './PlatformHealthStrip'
import { ScenarioScoreboard } from './ScenarioScoreboard'
import { ServiceMetricsGrid } from './ServiceMetricsGrid'

export function DashboardPage({ onOpenIncident }: { onOpenIncident: (incidentId: string) => void }) {
  const ready = usePoll(api.readyz, 'dash:readyz')
  const services = usePoll(() => api.services(), 'dash:services')
  const slo = usePoll(api.getSlo, 'dash:slo')
  const scenarios = usePoll(api.scenarios, 'dash:scenarios')
  const incidents = usePoll(() => api.incidents(), 'dash:incidents')

  const loadedScenarios = (scenarios.data?.scenarios ?? []).filter((s) => s.loaded)
  const [pickedDataset, setPickedDataset] = useState<string | null>(null)
  const activeDataset =
    (pickedDataset && loadedScenarios.some((s) => s.dataset_id === pickedDataset) ? pickedDataset : null) ??
    loadedScenarios[loadedScenarios.length - 1]?.dataset_id ??
    null

  const indicator = usePoll(() => api.indicator(activeDataset!), activeDataset ? `dash:ind:${activeDataset}` : null)

  const pageError = services.error ?? slo.error ?? scenarios.error ?? incidents.error ?? indicator.error

  return (
    <div className="space-y-5">
      <PlatformHealthStrip readyz={ready.data} error={ready.error} />

      <ErrorNote error={pageError} />

      {loadedScenarios.length > 1 && (
        <div className="flex items-center gap-3 text-xs text-slate-300">
          <span>Active dataset for service metrics:</span>
          <select
            value={activeDataset ?? ''}
            onChange={(e) => setPickedDataset(e.target.value)}
            className="rounded-lg border border-white/15 bg-slate-900/80 px-2.5 py-1 text-xs text-slate-100"
          >
            {loadedScenarios.map((s) => (
              <option key={s.dataset_id} value={s.dataset_id}>
                {s.scenario ? `${s.scenario} — ${s.title ?? s.dataset_id}` : s.dataset_id}
              </option>
            ))}
          </select>
        </div>
      )}

      <ServiceMetricsGrid
        services={services.data?.services ?? []}
        slo={slo.data}
        indicator={indicator.data}
        stale={!!(services.error || indicator.error)}
      />

      <ScenarioScoreboard
        scenarios={scenarios.data?.scenarios ?? []}
        incidents={incidents.data ?? []}
        onOpenIncident={onOpenIncident}
        stale={!!(scenarios.error || incidents.error)}
      />
    </div>
  )
}
