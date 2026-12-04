import { useState } from 'react'
import { api, MOCK_PANEL, toErrorInfo, type ErrorInfo } from '../../api'
import { usePoll } from '../../hooks/usePoll'
import type { ReplayResult } from '../../types'
import { Badge } from '../ui/Badge'
import { Button } from '../ui/Button'
import { Card } from '../ui/Card'
import { ErrorNote } from '../ui/ErrorNote'
import { useToast } from '../ui/Toast'
import { ReplaySummary } from './ReplaySummary'
import { ScenarioRow } from './ScenarioRow'
import { StageProgress } from './StageProgress'

export function ScenarioRunner({ onOpenIncident }: { onOpenIncident: (id: string) => void }) {
  const toast = useToast()
  const list = usePoll(api.scenarios, 'scenarios')
  const [selected, setSelected] = useState<string | null>(null)
  const [busy, setBusy] = useState<{ path: string; phase: 'replaying' | 'opening' } | null>(null)
  const [result, setResult] = useState<ReplayResult | null>(null)
  const [error, setError] = useState<ErrorInfo | null>(null)

  // A..R order; fixtures without a scenario letter go last.
  const scenarios = [...(list.data?.scenarios ?? [])].sort(
    (a, b) => (a.scenario ?? '\uffff').localeCompare(b.scenario ?? '\uffff') || a.path.localeCompare(b.path),
  )
  const current = scenarios.find((s) => s.path === selected) ?? null

  // Replay the fixture, then open its incident (GET /scenarios/{dataset}/attribution) and jump to the Incidents tab.
  async function replay(path: string) {
    setBusy({ path, phase: 'replaying' })
    setSelected(path)
    setError(null)
    try {
      const r = await api.replay(path)
      setResult(r)
      list.refresh()
      setBusy({ path, phase: 'opening' })
      const view = await api.scenarioAttribution(r.dataset_id)
      toast.success(`Scenario ${r.scenario ?? ''} replayed. Incident ${view.incident_id} opened.`)
      onOpenIncident(view.incident_id)
    } catch (e) {
      const info = toErrorInfo(e)
      setError(info)
      toast.error(`${info.error}: ${info.message}`)
    } finally {
      setBusy(null)
    }
  }

  // Scenario A: prefer the corrected fixture (CLAUDE.md), else any replayable A.
  const scenarioA =
    scenarios.find((s) => s.scenario === 'A' && s.replayable && s.path.includes('corrected')) ?? scenarios.find((s) => s.scenario === 'A' && s.replayable) ?? null

  return (
    <div className="grid gap-4 lg:grid-cols-2">
      <Card title="Fixture files" aside={<span className="max-w-[16rem] truncate font-mono text-xs text-slate-500" title={list.data?.fixtures_dir}>{list.data?.fixtures_dir}</span>}>
        <div className="mb-3 flex flex-wrap items-center gap-3 rounded-lg border border-sky-400/30 bg-sky-950/30 p-3">
          <Button
            disabled={!scenarioA || !!busy}
            title={scenarioA ? `Replays ${scenarioA.path}, then opens the incident` : 'No replayable scenario A fixture was found'}
            onClick={() => scenarioA && void replay(scenarioA.path)}
            className="px-5 py-2 font-semibold ring-2 ring-sky-300/40"
          >
            {busy?.phase === 'opening' ? 'Opening incident…' : busy ? 'Running…' : 'Run scenario A end to end'}
          </Button>
          <span className="text-xs text-slate-300">New here? Start with this. It loads the data, finds the cause and opens the incident for you.</span>
        </div>
        <ErrorNote error={list.error} />
        {list.data && scenarios.length === 0 && (
          <p className="text-sm text-slate-400">No fixture files found yet. Check that the API can see its fixtures folder, then reload this page.</p>
        )}
        <details className="group">
          <summary className="cursor-pointer select-none list-none text-sm font-medium text-slate-300 hover:text-slate-50">
            <span className="mr-2 inline-block text-slate-500 transition-transform group-open:rotate-90">▸</span>
            More scenarios ({scenarios.length})
          </summary>
          <div className="mt-3">
        <ul className="space-y-2">
          {scenarios.map((s) => (
            <ScenarioRow key={s.path} s={s} selected={s.path === selected} busy={busy?.path === s.path ? busy.phase : false} onSelect={() => setSelected(s.path)} onReplay={() => void replay(s.path)} />
          ))}
        </ul>
          </div>
        </details>
      </Card>
      <Card
        title={current ? `Pipeline · ${current.title ?? current.path}` : 'Pipeline'}
        aside={MOCK_PANEL.pipeline && <Badge tone="warn">mock</Badge>}
      >
        <ErrorNote error={error} />
        {current ? <StageProgress run={current.pipeline} /> : <p className="text-sm text-slate-400">Pick a fixture on the left and click Replay to see the pipeline run.</p>}
        {result && result.file === current?.path && <ReplaySummary r={result} />}
      </Card>
    </div>
  )
}
