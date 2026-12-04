import type { ScenarioFile } from '../../types'
import { bst } from '../../lib/time'
import { Badge } from '../ui/Badge'
import { Button } from '../ui/Button'

interface Props {
  s: ScenarioFile
  selected: boolean
  busy: false | 'replaying' | 'opening'
  onSelect: () => void
  onReplay: () => void
}

export function ScenarioRow({ s, selected, busy, onSelect, onReplay }: Props) {
  return (
    <li
      onClick={onSelect}
      className={`flex cursor-pointer items-center gap-3 rounded-lg border px-3.5 py-2.5 transition-all duration-150 ${
        selected
          ? 'border-sky-400/50 bg-sky-950/35 shadow-[0_0_20px_-10px_rgba(56,189,248,0.6)]'
          : 'border-white/[0.07] bg-white/[0.02] hover:border-white/15 hover:bg-white/[0.05]'
      }`}
    >
      <span className="w-8 shrink-0 truncate font-mono text-sm font-bold text-sky-300" title={s.scenario ?? undefined}>
        {s.scenario ?? '?'}
      </span>
      <div className="min-w-0 flex-1">
        <div className="truncate text-sm font-medium text-slate-100" title={s.title ?? s.path}>
          {s.title ?? s.path}
        </div>
        <div className="truncate font-mono text-xs text-slate-400" title={s.path}>
          {s.path}
        </div>
      </div>
      <span className="shrink-0 whitespace-nowrap">
      {s.loaded ? (
        <Badge tone="good" title={`last replayed ${bst(s.last_replayed_at)}`}>
          loaded
        </Badge>
      ) : (
        <Badge>not loaded</Badge>
      )}
      </span>
      <Button
        className="shrink-0 whitespace-nowrap"
        disabled={!s.replayable || !!busy}
        onClick={(e) => {
          e.stopPropagation()
          onReplay()
        }}
      >
        {busy === 'opening' ? 'Opening incident…' : busy ? 'Replaying…' : 'Replay'}
      </Button>
    </li>
  )
}
