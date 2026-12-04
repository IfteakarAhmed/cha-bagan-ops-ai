import type { AssumptionEval } from '../../types'
import { burn } from '../../lib/time'
import { Badge } from '../ui/Badge'

export function TierTable({ ev, active }: { ev: AssumptionEval; active: boolean }) {
  return (
    <div className={`rounded border p-3 ${active ? 'border-sky-700' : 'border-slate-800'}`}>
      <div className="mb-2 flex items-center gap-2">
        <span className="font-mono text-sm text-slate-200">{ev.assumption}</span>
        {active && <Badge tone="info">applied</Badge>}
      </div>
      <p className="mb-2 text-xs text-slate-500">{ev.meaning}</p>
      <table className="w-full text-xs">
        <thead className="text-left text-slate-500">
          <tr>
            <th className="px-2 py-1">Tier</th>
            <th className="px-2">Long window</th>
            <th className="px-2">Short window</th>
            <th className="px-2">Threshold</th>
            <th className="px-2 text-right">Result</th>
          </tr>
        </thead>
        <tbody className="font-mono text-slate-300">
          {ev.tiers.map((t) => (
            <tr key={t.tier} className="border-t border-slate-800">
              <td className="px-2 py-1.5">{t.tier}</td>
              <td className={`whitespace-nowrap px-2 ${t.long_exceeds ? 'text-red-300' : ''}`}>
                {t.long_window} {burn(t.long_burn)}
              </td>
              <td className={`whitespace-nowrap px-2 ${t.short_exceeds ? 'text-red-300' : ''}`}>
                {t.short_window} {burn(t.short_burn)}
              </td>
              <td className="whitespace-nowrap px-2">≥ {burn(t.factor)}</td>
              <td className="whitespace-nowrap px-2 text-right">{t.fires ? <Badge tone="bad">fired</Badge> : <Badge>not fired</Badge>}</td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  )
}
