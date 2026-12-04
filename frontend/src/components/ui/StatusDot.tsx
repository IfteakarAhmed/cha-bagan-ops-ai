export type DotState = 'up' | 'down' | 'unknown'

const COLORS: Record<DotState, string> = { up: 'bg-emerald-400', down: 'bg-red-500', unknown: 'bg-slate-500' }

export function StatusDot({ label, state, detail }: { label: string; state: DotState; detail?: string }) {
  return (
    <span className="inline-flex items-center gap-1.5 text-xs text-slate-300" title={detail}>
      <span className={`h-2 w-2 rounded-full ${COLORS[state]}`} />
      {label}
    </span>
  )
}
