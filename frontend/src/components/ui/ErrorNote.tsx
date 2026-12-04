import type { ErrorInfo } from '../../api'

export function ErrorNote({ error }: { error: ErrorInfo | string | null | undefined }) {
  if (!error) return null
  if (typeof error === 'string') {
    return <p className="rounded border border-red-900 bg-red-950/60 px-3 py-2 text-sm text-red-300">{error}</p>
  }
  return (
    <div className="rounded border border-red-900 bg-red-950/60 px-3 py-2 text-sm text-red-300" role="alert">
      <span className="mr-2 inline-block rounded border border-red-800 bg-red-900/60 px-1.5 py-0.5 font-mono text-xs text-red-200">
        {error.error}
      </span>
      <span>{error.message}</span>
    </div>
  )
}
