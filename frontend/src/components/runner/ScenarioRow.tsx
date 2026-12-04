import type { ScenarioFile } from '../../types'
import { bst } from '../../lib/time'
import { Badge } from '../ui/Badge'
import { Button } from '../ui/Button'

interface Props {
  s: ScenarioFile
  selected: boolean
  busy: boolean
  onSelect: () => void
  onReplay: () => void
}

export function ScenarioRow({ s, selected, busy, onSelect, onReplay }: Props) {
  return (
    <li
      onClick={onSelect}
      className={`flex cursor-pointer items-center gap-3 rounded-md border px-3 py-2 ${selected ? 'border-sky-700 bg-slate-800/70' : 'border-slate-800 hover:bg-slate-800/40'}`}
    >
      <span className="w-6 font-mono text-sm font-semibold text-sky-300">{s.scenario ?? '?'}</span>
      <div className="min-w-0 flex-1">
        <div className="truncate text-sm text-slate-100">{s.title ?? s.path}</div>
        <div className="truncate font-mono text-xs text-slate-500">{s.path}</div>
      </div>
      {s.loaded ? <Badge tone="good" title={`last replayed ${bst(s.last_replayed_at)}`}>loaded</Badge> : <Badge>not loaded</Badge>}
      <Button
        disabled={!s.replayable || busy}
        onClick={(e) => {
          e.stopPropagation()
          onReplay()
        }}
      >
        {busy ? 'Replaying…' : 'Replay'}
      </Button>
    </li>
  )
}
