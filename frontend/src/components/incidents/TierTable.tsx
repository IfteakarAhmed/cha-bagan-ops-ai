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
            <th className="py-1">Tier</th>
            <th>Long window</th>
            <th>Short window</th>
            <th>Threshold</th>
            <th className="text-right">Result</th>
          </tr>
        </thead>
        <tbody className="font-mono text-slate-300">
          {ev.tiers.map((t) => (
            <tr key={t.tier} className="border-t border-slate-800">
              <td className="py-1">{t.tier}</td>
              <td className={t.long_exceeds ? 'text-red-300' : ''}>
                {t.long_window} {burn(t.long_burn)}
              </td>
              <td className={t.short_exceeds ? 'text-red-300' : ''}>
                {t.short_window} {burn(t.short_burn)}
              </td>
              <td>≥ {burn(t.factor)}</td>
              <td className="text-right">{t.fires ? <Badge tone="bad">fired</Badge> : <Badge>not fired</Badge>}</td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  )
}
