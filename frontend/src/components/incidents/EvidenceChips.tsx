import type { Evidence } from '../../types'

const KIND: Record<Evidence['kind'], string> = {
  metric: 'border-violet-800 text-violet-300',
  log: 'border-amber-800 text-amber-300',
  span: 'border-teal-800 text-teal-300',
  change: 'border-sky-800 text-sky-300',
}

export function EvidenceChips({ items, onOpen }: { items: Evidence[]; onOpen: (e: Evidence) => void }) {
  return (
    <div className="flex flex-wrap gap-2">
      {items.map((e) => (
        <button key={e.id} title={e.summary} onClick={() => onOpen(e)} className={`rounded-full border bg-slate-900 px-2.5 py-1 font-mono text-xs hover:bg-slate-800 ${KIND[e.kind]}`}>
          {e.kind} · {e.id}
        </button>
      ))}
    </div>
  )
}
