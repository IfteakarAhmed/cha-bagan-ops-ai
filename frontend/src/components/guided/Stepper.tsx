import { STEPS } from '../../lib/guided'

export function Stepper({ index, allDone, warn }: { index: number; allDone: boolean; warn?: boolean }) {
  return (
    <ol className="flex items-center gap-1 overflow-x-auto rounded-xl border border-white/[0.09] bg-slate-900/55 px-4 py-3" aria-label="Progress">
      {STEPS.map((label, n) => {
        const done = allDone || n < index
        const current = !allDone && n === index
        return (
          <li key={label} className="flex items-center gap-1" aria-current={current ? 'step' : undefined}>
            <span
              className={`flex items-center gap-2 whitespace-nowrap rounded-full px-3 py-1.5 text-sm font-medium ${
                current
                  ? `${warn ? 'bg-amber-500 shadow-[0_0_16px_-2px_rgba(245,158,11,0.7)]' : 'bg-sky-500 shadow-[0_0_16px_-2px_rgba(14,165,233,0.7)]'} text-white`
                  : done
                    ? 'bg-emerald-950/70 text-emerald-200'
                    : 'text-slate-500'
              }`}
            >
              <span className={`flex h-5 w-5 items-center justify-center rounded-full text-[11px] font-bold ${current ? 'bg-white/25' : done ? 'bg-emerald-500/30' : 'border border-slate-600'}`}>
                {done ? '✓' : n + 1}
              </span>
              {label}
            </span>
            {n < STEPS.length - 1 && <span className={`h-px w-4 sm:w-8 ${done ? 'bg-emerald-500/50' : 'bg-slate-700'}`} />}
          </li>
        )
      })}
    </ol>
  )
}
