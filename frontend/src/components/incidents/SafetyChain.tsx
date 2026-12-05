import type { GuardVerdict } from '../../types'
import { Badge, type Tone } from '../ui/Badge'

const OUTCOME: Record<string, { tone: Tone; label: string; glow?: boolean }> = {
  PASS: { tone: 'good', label: '✓ PASS' },
  HOLD: { tone: 'warn', label: '⏸ HOLD', glow: true },
  REFUSE: { tone: 'bad', label: '⛔ REFUSE', glow: true },
}

const hasContent = (ev: Record<string, unknown> | null | undefined) => !!ev && Object.keys(ev).length > 0

/**
 * The safety chain for one action: every guard in the order the backend ran it, with its outcome and its own reason.
 * A REFUSE ends the chain on the server, so guards after it have no verdict; that is said, not hidden.
 */
export function SafetyChain({ verdicts, onInspect }: { verdicts: GuardVerdict[]; onInspect: (guard: string, evidence: Record<string, unknown>) => void }) {
  if (verdicts.length === 0) return null
  const refusedAt = verdicts.findIndex((v) => v.outcome === 'REFUSE')
  return (
    <div>
      <h4 className="mb-1.5 text-xs font-semibold uppercase tracking-[0.12em] text-slate-400">Safety chain, in the order it ran</h4>
      <ol className="space-y-1.5">
        {verdicts.map((v, idx) => {
          const ob = OUTCOME[v.outcome] ?? { tone: 'neutral' as Tone, label: v.outcome }
          return (
            <li
              key={`${v.guard}:${idx}`}
              className={`rounded-lg border px-3 py-2 text-sm ${
                v.outcome === 'REFUSE' ? 'border-rose-500/50 bg-rose-950/30' : v.outcome === 'HOLD' ? 'border-amber-400/40 bg-amber-950/20' : 'border-white/[0.07] bg-white/[0.02]'
              }`}
            >
              <div className="flex flex-wrap items-center gap-x-3 gap-y-1">
                <span className="font-mono text-xs text-slate-500">{idx + 1}</span>
                <span className="font-mono text-xs font-semibold text-slate-100">{v.guard}</span>
                <Badge tone={ob.tone} glow={ob.glow}>
                  {ob.label}
                </Badge>
                {hasContent(v.evidence) && (
                  <button
                    type="button"
                    onClick={() => onInspect(v.guard, v.evidence as Record<string, unknown>)}
                    className="ml-auto rounded border border-sky-400/35 bg-sky-950/50 px-2 py-0.5 font-mono text-[11px] text-sky-200 hover:bg-sky-900/60"
                  >
                    inspect
                  </button>
                )}
              </div>
              <p className="mt-1 break-words text-slate-300">{v.reason}</p>
            </li>
          )
        })}
      </ol>
      {refusedAt >= 0 && <p className="mt-1.5 text-xs text-rose-200">The chain stopped at {verdicts[refusedAt].guard}. Guards after it were not evaluated.</p>}
    </div>
  )
}
