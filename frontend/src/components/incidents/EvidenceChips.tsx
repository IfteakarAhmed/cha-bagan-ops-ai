import type { AttributionEvidence, EvidenceRef } from '../../types'

export type EvidenceKind = 'metric' | 'log' | 'span'
export interface EvidenceChipItem {
  kind: EvidenceKind
  ref: EvidenceRef
}

const KIND_STYLE: Record<EvidenceKind, string> = {
  metric: 'border-violet-400/40 bg-violet-950/40 text-violet-200 hover:border-violet-300/70 hover:bg-violet-900/50',
  log: 'border-amber-400/40 bg-amber-950/40 text-amber-200 hover:border-amber-300/70 hover:bg-amber-900/50',
  span: 'border-teal-400/40 bg-teal-950/40 text-teal-200 hover:border-teal-300/70 hover:bg-teal-900/50',
}

export function flattenEvidence(ev: AttributionEvidence | null | undefined): EvidenceChipItem[] {
  if (!ev) return []
  return [
    ...(ev.metrics ?? []).map((ref) => ({ kind: 'metric' as const, ref })),
    ...(ev.logs ?? []).map((ref) => ({ kind: 'log' as const, ref })),
    ...(ev.spans ?? []).map((ref) => ({ kind: 'span' as const, ref })),
  ]
}

export function EvidenceChips({ items, onOpen }: { items: EvidenceChipItem[]; onOpen: (e: EvidenceChipItem) => void }) {
  if (items.length === 0) return <p className="text-xs text-slate-400">No evidence records linked.</p>
  return (
    <div className="flex flex-wrap gap-2">
      {items.map((e) => (
        <button
          key={`${e.kind}:${e.ref.id}`}
          title={e.ref.what}
          onClick={() => onOpen(e)}
          className={`rounded-full border px-3 py-1 font-mono text-xs backdrop-blur-sm transition-all duration-150 active:scale-95 ${KIND_STYLE[e.kind]}`}
        >
          {e.kind} · {e.ref.id}
          {e.ref.stand_in ? ' (stand-in)' : ''}
        </button>
      ))}
    </div>
  )
}
