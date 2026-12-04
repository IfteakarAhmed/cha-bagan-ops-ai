import type { Indicator, PathResult } from '../../types'
import { burn, num, pct } from '../../lib/time'
import { Badge } from '../ui/Badge'

const cell = (i: Indicator) => `${pct(i.error_rate, 3)} · ${burn(i.burn_rate)}`

export function ExclusionTable({ path, visible }: { path: PathResult; visible: Indicator }) {
  return (
    <div className="overflow-x-auto">
      <table className="w-full text-xs">
        <thead className="text-left text-slate-500">
          <tr>
            <th className="px-2 py-1">Rule</th>
            <th className="px-2">State</th>
            <th className="px-2 text-right">Removed</th>
            <th className="px-2">Explanation</th>
            <th className="px-2 text-right">Indicator without this rule</th>
          </tr>
        </thead>
        <tbody className="text-slate-300">
          {path.rules.map((r) => (
            <tr key={r.rule} className="border-t border-slate-800 align-top">
              <td className="px-2 py-1.5 font-mono">{r.rule}</td>
              <td className="px-2">{r.applied ? <Badge tone="good">applied</Badge> : <Badge>off</Badge>}</td>
              <td className="px-2 text-right font-mono">
                {num(r.removed)}
                {r.removed > 0 && <div className="text-slate-500">{num(r.removed_errors)} failed</div>}
              </td>
              <td className="max-w-xs px-2">
                <div>{r.explanation}</div>
                <div className="text-slate-500">{r.description}</div>
              </td>
              <td className="whitespace-nowrap px-2 text-right font-mono">{cell(r.without_rule)}</td>
            </tr>
          ))}
          <tr className="border-t border-slate-700 font-medium">
            <td className="px-2 py-1.5" colSpan={2}>
              User-visible (all applied)
            </td>
            <td className="px-2 text-right font-mono">{num(path.removed_total)}</td>
            <td />
            <td className="whitespace-nowrap px-2 text-right font-mono">{cell(visible)}</td>
          </tr>
        </tbody>
      </table>
    </div>
  )
}
