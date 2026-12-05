import { useState } from 'react'
import { api, getRole, MOCK_PANEL, toErrorInfo, type ErrorInfo } from '../../api'
import { roleBlock } from '../../lib/perms'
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
  const [folder, setFolder] = useState('')
  const [loading, setLoading] = useState(false)
  const [loadError, setLoadError] = useState<ErrorInfo | null>(null)
  const [loaded, setLoaded] = useState<string | null>(null)
  const loadBlock = roleBlock(getRole(), 'load_dataset')

  // Load a judge-supplied dataset folder (POST /admin/dataset). The API resets all state, then the list is read again.
  async function loadDataset() {
    setLoading(true)
    setLoadError(null)
    setLoaded(null)
    try {
      const r = await api.loadDataset(folder.trim())
      setSelected(null)
      setResult(null)
      setError(null)
      list.refresh()
      const msg = `Dataset loaded: ${r.scenarios.length} scenario file${r.scenarios.length === 1 ? '' : 's'} found in ${r.active_dataset}.`
      setLoaded(msg)
      toast.success(msg)
    } catch (e) {
      setLoadError(toErrorInfo(e))
    } finally {
      setLoading(false)
    }
  }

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
        <div className="mb-3 space-y-2 rounded-lg border border-slate-600/40 bg-slate-900/40 p-3">
          <div className="text-xs text-slate-300">
            Active dataset folder: <span className="break-all font-mono text-sky-200" data-testid="active-dataset">{list.data?.active_dataset ?? list.data?.fixtures_dir ?? '…'}</span>
          </div>
          <div className="flex flex-wrap items-center gap-2">
            <input
              value={folder}
              onChange={(e) => setFolder(e.target.value)}
              placeholder="Dataset folder, absolute path (e.g. /data/new-fixtures)"
              aria-label="Dataset folder"
              disabled={!!loadBlock || loading}
              className="min-w-[14rem] flex-1 rounded-md border border-slate-600 bg-slate-950/60 px-2.5 py-1.5 font-mono text-xs text-slate-100 disabled:opacity-50"
            />
            <Button disabled={!!loadBlock || loading || !folder.trim()} title={loadBlock ?? 'Validates the folder, resets all state, then switches to it'} onClick={() => void loadDataset()}>
              {loading ? 'Loading…' : 'Load'}
            </Button>
          </div>
          {loadBlock && <p className="text-xs text-amber-300">Only a Platform engineer can load a dataset folder. Switch role to use this.</p>}
          {!loadBlock && <p className="text-xs text-slate-400">Loading a folder resets all incidents and replayed data.</p>}
          {loadError && <ErrorNote error={loadError} />}
          {loaded && <p className="rounded-lg border border-emerald-400/40 bg-emerald-950/50 px-3 py-2 text-sm text-emerald-200" role="status">{loaded}</p>}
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
