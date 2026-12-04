import type { AttributionEvidence, EvidenceRef } from '../../types'

export type EvidenceKind = 'metric' | 'log' | 'span'
export interface EvidenceChipItem {
  kind: EvidenceKind
  ref: EvidenceRef
}

const KIND_STYLE: Record<EvidenceKind, string> = {
  metric: 'border-violet-800 text-violet-300',
  log: 'border-amber-800 text-amber-300',
  span: 'border-teal-800 text-teal-300',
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
  if (items.length === 0) return <p className="text-xs text-slate-500">No evidence records linked.</p>
  return (
    <div className="flex flex-wrap gap-2">
      {items.map((e) => (
        <button
          key={`${e.kind}:${e.ref.id}`}
          title={e.ref.what}
          onClick={() => onOpen(e)}
          className={`rounded-full border bg-slate-900 px-2.5 py-1 font-mono text-xs hover:bg-slate-800 ${KIND_STYLE[e.kind]}`}
        >
          {e.kind} · {e.ref.id}
          {e.ref.stand_in ? ' (stand-in)' : ''}
        </button>
      ))}
    </div>
  )
}
