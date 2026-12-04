export type DotState = 'up' | 'warn' | 'down' | 'unknown'

const COLORS: Record<DotState, string> = {
  up: 'bg-emerald-400 shadow-[0_0_10px_2px_rgba(52,211,153,0.65)]',
  warn: 'bg-amber-400 shadow-[0_0_10px_2px_rgba(251,191,36,0.6)]',
  down: 'bg-rose-500 shadow-[0_0_10px_2px_rgba(244,63,94,0.7)]',
  unknown: 'bg-slate-500',
}

export function StatusDot({ label, state, detail }: { label: string; state: DotState; detail?: string }) {
  return (
    <span className="inline-flex items-center gap-2 text-xs font-medium text-slate-200" title={detail}>
      <span className="relative flex h-2.5 w-2.5 items-center justify-center">
        {state === 'up' && <span className="absolute inline-flex h-full w-full animate-ping rounded-full bg-emerald-400/50" />}
        <span className={`relative inline-flex h-2 w-2 rounded-full ${COLORS[state]}`} />
      </span>
      {label}
    </span>
  )
}
