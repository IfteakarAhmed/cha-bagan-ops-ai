import { useState } from 'react'
import { api, type ErrorInfo } from '../../api'
import { bst } from '../../lib/time'
import type { Attribution } from '../../types'
import { Badge } from '../ui/Badge'
import { Card } from '../ui/Card'
import { Drawer } from '../ui/Drawer'
import { ErrorNote } from '../ui/ErrorNote'
import { EvidenceChips, flattenEvidence, type EvidenceChipItem } from './EvidenceChips'

export function AttributionCard({ a, datasetId, error }: { a: Attribution | null; datasetId?: string; error: ErrorInfo | null }) {
  const [open, setOpen] = useState<EvidenceChipItem | null>(null)
  const [rawRecord, setRawRecord] = useState<unknown>(undefined)

  async function openChip(item: EvidenceChipItem) {
    setOpen(item)
    if (item.ref.raw !== undefined) {
      setRawRecord(item.ref.raw)
      return
    }
    setRawRecord(undefined)
    const dsId = a?.dataset_id ?? datasetId
    if (!dsId) return
    try {
      const res = await api.observations(dsId, item.kind)
      const found = (res.items ?? []).find((x) => typeof x === 'object' && x !== null && 'id' in x && (x as { id: unknown }).id === item.ref.id)
      setRawRecord(found ?? item.ref)
    } catch {
      setRawRecord(item.ref)
    }
  }

  if (error && !a) {
    return (
      <Card title="Attribution">
        <ErrorNote error={error} />
      </Card>
    )
  }
  if (!a) {
    return (
      <Card title="Attribution">
        <p className="text-sm text-slate-500">Loading attribution…</p>
      </Card>
    )
  }

  const c = a.change_event
  const obj = a.object
  const objLabel = obj ? `${obj.kind}/${obj.name}${obj.subset ? ` (subset ${obj.subset})` : ''}` : '—'
  const chips = flattenEvidence(a.evidence)
  const isDeclined = a.status === 'DECLINED'

  return (
    <Card
      title="Attribution"
      aside={
        <div className="flex items-center gap-2">
          <Badge tone={isDeclined ? 'warn' : 'info'}>{a.status}</Badge>
          {a.processing && (
            <Badge tone="warn" title="Processing state is separate from human confirmation">
              {a.processing}
            </Badge>
          )}
        </div>
      }
    >
      <ErrorNote error={error} />
      <dl className="grid grid-cols-[8rem_1fr] gap-y-1.5 text-sm">
        <dt className="text-slate-500">Cause kind</dt>
        <dd className="text-slate-200">{a.cause_kind ?? 'unattributed'}</dd>
        <dt className="text-slate-500">Object</dt>
        <dd className="font-mono text-slate-200">{objLabel}</dd>
        {(a.fields ?? []).length > 0 && (
          <>
            <dt className="text-slate-500">Fields</dt>
            <dd className="space-y-1">
              {(a.fields ?? []).map((ch) => (
                <div key={`${ch.field}:${ch.revision_id ?? ''}`} className="font-mono text-xs text-slate-200">
                  {ch.field}: <span className="text-red-300">{ch.previous_value ?? '—'}</span> → <span className="text-emerald-300">{ch.current_value ?? '—'}</span>
                </div>
              ))}
            </dd>
          </>
        )}
        {c && (
          <>
            <dt className="text-slate-500">Commit</dt>
            <dd className="text-slate-200">
              <span className="font-mono">{c.commit_sha}</span>
              {c.author && ` · ${c.author}`}
              {c.message && <div className="text-xs text-slate-400">{c.message}</div>}
            </dd>
            <dt className="text-slate-500">Times</dt>
            <dd className="text-xs text-slate-300">
              committed {bst(c.committed_at)} · merged {bst(c.merged_at)} · synced {bst(c.synced_at)}
            </dd>
          </>
        )}
      </dl>

      {a.summary && <p className="mt-3 text-sm text-slate-300">{a.summary}</p>}

      {(a.missing_evidence ?? []).length > 0 && (
        <div className="mt-3 rounded border border-amber-900/70 bg-amber-950/30 p-3 text-xs text-amber-200">
          <div className="font-semibold uppercase tracking-wider text-amber-300">Missing evidence / notes</div>
          <ul className="mt-1 space-y-1">
            {(a.missing_evidence ?? []).map((m, idx) => (
              <li key={idx}>
                <span className="font-mono">{m.kind}</span>: {m.what}
              </li>
            ))}
          </ul>
          {a.review_question && <p className="mt-2 text-amber-100">Review question: {a.review_question}</p>}
        </div>
      )}

      <h3 className="mb-2 mt-4 text-xs font-semibold uppercase tracking-wider text-slate-500">Evidence</h3>
      <EvidenceChips items={chips} onOpen={(item) => void openChip(item)} />

      {(a.ruled_out ?? []).length > 0 && (
        <>
          <h3 className="mb-2 mt-4 text-xs font-semibold uppercase tracking-wider text-slate-500">Ruled out</h3>
          <ul className="space-y-1 text-xs text-slate-400">
            {(a.ruled_out ?? []).map((r, idx) => (
              <li key={r.record_id ?? idx}>
                <span className="font-mono text-slate-300">{r.candidate}</span>: {r.reason}
              </li>
            ))}
          </ul>
        </>
      )}

      {open && (
        <Drawer title={`${open.kind} · ${open.ref.id}`} onClose={() => setOpen(null)}>
          <p className="mb-3 text-sm text-slate-400">{open.ref.what}</p>
          <pre className="whitespace-pre-wrap break-all rounded bg-slate-900 p-3 font-mono text-xs text-slate-200">
            {rawRecord === undefined ? 'Loading record…' : JSON.stringify(rawRecord, null, 2)}
          </pre>
        </Drawer>
      )}
    </Card>
  )
}
