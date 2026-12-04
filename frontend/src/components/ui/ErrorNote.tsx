import type { ErrorInfo } from '../../api'

function hasDetail(d: unknown): boolean {
  if (d === null || d === undefined) return false
  if (typeof d === 'object') return Object.keys(d as Record<string, unknown>).length > 0
  return true
}

export function ErrorNote({ error }: { error: ErrorInfo | string | null | undefined }) {
  if (!error) return null
  if (typeof error === 'string') {
    return (
      <p className="rounded-lg border border-rose-500/40 bg-rose-950/60 px-3.5 py-2.5 text-sm text-rose-200 backdrop-blur-sm" role="alert">
        {error}
      </p>
    )
  }
  return (
    <div className="rounded-lg border border-rose-500/40 bg-rose-950/60 px-3.5 py-2.5 text-sm text-rose-200 backdrop-blur-sm" role="alert">
      <div className="flex flex-wrap items-baseline gap-2">
        <span className="inline-block rounded border border-rose-400/50 bg-rose-900/70 px-1.5 py-0.5 font-mono text-xs font-semibold text-rose-100">
          {error.error}
        </span>
        <span>{error.message}</span>
      </div>
      {hasDetail(error.detail) && (
        <pre className="mt-2 overflow-x-auto rounded border border-rose-500/25 bg-slate-950/60 p-2 font-mono text-[11px] text-rose-200/90">
          {JSON.stringify(error.detail, null, 2)}
        </pre>
      )}
    </div>
  )
}
