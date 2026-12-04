import type { PipelineRun, StageStatus } from '../../types'

const STYLE: Record<StageStatus, string> = {
  pending: 'border-slate-700 text-slate-500',
  running: 'border-sky-500 bg-sky-950 text-sky-300 animate-pulse',
  done: 'border-emerald-700 bg-emerald-950 text-emerald-300',
  ended: 'border-amber-600 bg-amber-950 text-amber-300',
  failed: 'border-red-600 bg-red-950 text-red-300',
}

export function StageProgress({ run }: { run: PipelineRun | null | undefined }) {
  if (!run) return <p className="text-sm text-slate-500">Not replayed yet. Pipeline stages appear here after Replay.</p>
  return (
    <div>
      <ol className="flex flex-wrap gap-2">
        {run.stages.map((s) => (
          <li key={s.name} title={s.reason ?? undefined} className={`rounded border px-3 py-1.5 text-xs ${STYLE[s.status]}`}>
            <div className="font-medium">{s.name}</div>
            <div className="text-[10px] uppercase tracking-wide opacity-80">{s.status}</div>
          </li>
        ))}
      </ol>
      {run.end_reason && (
        <p className="mt-3 text-sm text-slate-300">
          <span className="text-slate-500">End reason: </span>
          {run.end_reason}
        </p>
      )}
    </div>
  )
}
