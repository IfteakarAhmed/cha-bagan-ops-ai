import type { GuardReason } from '../../lib/guards'

/** "Needs human approval because <guard>: <reason>". The first hold leads; any others are listed under it. */
export function HoldBanner({ holds, approverRoles }: { holds: GuardReason[]; approverRoles?: string[] }) {
  if (holds.length === 0) return null
  const [first, ...rest] = holds
  return (
    <div role="status" className="rounded-xl border border-amber-400/60 border-l-4 border-l-amber-400 bg-amber-950/40 p-4 shadow-[0_0_30px_-14px_rgba(251,191,36,0.7)]">
      <p className="text-base font-semibold text-amber-50">
        Needs human approval because <span className="font-mono">{first.guard}</span>: {first.reason}
      </p>
      {rest.length > 0 && (
        <details className="mt-2 text-sm text-amber-100/90">
          <summary className="cursor-pointer select-none">Also held by {rest.length} more guard{rest.length === 1 ? '' : 's'}</summary>
          <ul className="mt-1.5 space-y-1 pl-4">
            {rest.map((h, idx) => (
              <li key={`${h.guard}:${idx}`} className="list-disc">
                <span className="font-mono">{h.guard}</span>: {h.reason}
              </li>
            ))}
          </ul>
        </details>
      )}
      {approverRoles && approverRoles.length > 0 && <p className="mt-2 text-xs text-amber-200/80">Who can approve: {approverRoles.join(', ')}.</p>}
    </div>
  )
}
