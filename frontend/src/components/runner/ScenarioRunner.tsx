import { useState } from 'react'
import { api, MOCK_PANEL, toErrorInfo, type ErrorInfo } from '../../api'
import { usePoll } from '../../hooks/usePoll'
import type { ReplayResult } from '../../types'
import { Badge } from '../ui/Badge'
import { Card } from '../ui/Card'
import { ErrorNote } from '../ui/ErrorNote'
import { ReplaySummary } from './ReplaySummary'
import { ScenarioRow } from './ScenarioRow'
import { StageProgress } from './StageProgress'

export function ScenarioRunner() {
  const list = usePoll(api.scenarios, 'scenarios')
  const [selected, setSelected] = useState<string | null>(null)
  const [busy, setBusy] = useState<string | null>(null)
  const [result, setResult] = useState<ReplayResult | null>(null)
  const [error, setError] = useState<ErrorInfo | null>(null)

  const scenarios = list.data?.scenarios ?? []
  const current = scenarios.find((s) => s.path === selected) ?? null

  async function replay(path: string) {
    setBusy(path)
    setSelected(path)
    setError(null)
    try {
      setResult(await api.replay(path))
      list.refresh()
    } catch (e) {
      setError(toErrorInfo(e))
    } finally {
      setBusy(null)
    }
  }

  return (
    <div className="grid gap-4 lg:grid-cols-2">
      <Card title="Fixture files" aside={<span className="font-mono text-xs text-slate-500">{list.data?.fixtures_dir}</span>}>
        <ErrorNote error={list.error} />
        {list.data && scenarios.length === 0 && <p className="text-sm text-slate-500">No fixture files found.</p>}
        <ul className="space-y-2">
          {scenarios.map((s) => (
            <ScenarioRow key={s.path} s={s} selected={s.path === selected} busy={busy === s.path} onSelect={() => setSelected(s.path)} onReplay={() => void replay(s.path)} />
          ))}
        </ul>
      </Card>
      <Card
        title={current ? `Pipeline · ${current.title ?? current.path}` : 'Pipeline'}
        aside={MOCK_PANEL.pipeline && <Badge tone="warn">mock</Badge>}
      >
        <ErrorNote error={error} />
        {current ? <StageProgress run={current.pipeline} /> : <p className="text-sm text-slate-500">Select a fixture to see its pipeline.</p>}
        {result && result.file === current?.path && <ReplaySummary r={result} />}
      </Card>
    </div>
  )
}
