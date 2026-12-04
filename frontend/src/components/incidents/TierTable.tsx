import type { AssumptionEval } from '../../types'
import { burn } from '../../lib/time'
import { Badge } from '../ui/Badge'

export function TierTable({ ev, active }: { ev: AssumptionEval; active: boolean }) {
  return (
    <div
      className={`rounded-xl border p-4 transition-colors ${
        active
          ? 'border-sky-400/40 bg-sky-950/20 shadow-[0_0_24px_-12px_rgba(56,189,248,0.5)]'
          : 'border-white/[0.07] bg-white/[0.02]'
      }`}
    >
      <div className="mb-1.5 flex items-center gap-2">
        <span className="font-mono text-sm font-medium text-slate-100">{ev.assumption}</span>
        {active && <Badge tone="info" glow>applied</Badge>}
      </div>
      <p className="mb-3 text-xs text-slate-400">{ev.meaning}</p>
      <table className="w-full text-xs">
        <thead className="text-left text-slate-400">
          <tr>
            <th className="px-2 py-1.5">Tier</th>
            <th className="px-2">Long window</th>
            <th className="px-2">Short window</th>
            <th className="px-2">Threshold</th>
            <th className="px-2 text-right">Result</th>
          </tr>
        </thead>
        <tbody className="font-mono text-slate-200">
          {ev.tiers.map((t) => (
            <tr key={t.tier} className="border-t border-white/[0.06]">
              <td className="px-2 py-2">{t.tier}</td>
              <td className={`whitespace-nowrap px-2 ${t.long_exceeds ? 'text-rose-300' : ''}`}>
                {t.long_window} {burn(t.long_burn)}
              </td>
              <td className={`whitespace-nowrap px-2 ${t.short_exceeds ? 'text-rose-300' : ''}`}>
                {t.short_window} {burn(t.short_burn)}
              </td>
              <td className="whitespace-nowrap px-2 text-slate-300">≥ {burn(t.factor)}</td>
              <td className="whitespace-nowrap px-2 text-right">
                {t.fires ? <Badge tone="bad" glow>fired</Badge> : <Badge>not fired</Badge>}
              </td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  )
}
