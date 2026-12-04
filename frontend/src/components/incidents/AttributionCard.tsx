import { useState } from 'react'
import type { Attribution, Evidence } from '../../types'
import { bst } from '../../lib/time'
import { Badge } from '../ui/Badge'
import { Card } from '../ui/Card'
import { Drawer } from '../ui/Drawer'
import { EvidenceChips } from './EvidenceChips'

export function AttributionCard({ a, missing }: { a: Attribution | null; missing: string | null }) {
  const [open, setOpen] = useState<Evidence | null>(null)
  if (!a) return <Card title="Attribution"><p className="text-sm text-slate-500">{missing ?? 'No cause attributed yet.'}</p></Card>
  const c = a.commit
  return (
    <Card title="Attribution" aside={<Badge tone={a.state === 'confirmed' ? 'good' : 'warn'} title="A generated attribution is not a confirmed cause">{a.state}</Badge>}>
      <dl className="grid grid-cols-[7rem_1fr] gap-y-1.5 text-sm">
        <dt className="text-slate-500">Cause kind</dt>
        <dd className="text-slate-200">{a.cause_kind}</dd>
        <dt className="text-slate-500">Object</dt>
        <dd className="font-mono text-slate-200">{a.object}</dd>
        <dt className="text-slate-500">Fields</dt>
        <dd className="space-y-1">
          {a.changes.map((ch) => (
            <div key={ch.field} className="font-mono text-xs text-slate-200">
              {ch.field}: <span className="text-red-300">{ch.old}</span> → <span className="text-emerald-300">{ch.new}</span>
            </div>
          ))}
        </dd>
        <dt className="text-slate-500">Commit</dt>
        <dd className="text-slate-200">
          <span className="font-mono">{c.sha}</span> · {c.author}
          <div className="text-xs text-slate-400">{c.message}</div>
        </dd>
        <dt className="text-slate-500">Times</dt>
        <dd className="text-xs text-slate-300">
          committed {bst(c.committed_at)} · merged {bst(c.merged_at)} · synced {bst(c.synced_at)}
        </dd>
      </dl>
      <p className="mt-3 text-sm text-slate-300">{a.narrative}</p>

      <h3 className="mb-2 mt-4 text-xs font-semibold uppercase tracking-wider text-slate-500">Evidence</h3>
      <EvidenceChips items={a.evidence} onOpen={setOpen} />

      {a.ruled_out.length > 0 && (
        <>
          <h3 className="mb-2 mt-4 text-xs font-semibold uppercase tracking-wider text-slate-500">Ruled out</h3>
          <ul className="space-y-1 text-xs text-slate-400">
            {a.ruled_out.map((r) => (
              <li key={r.revision_id}>
                <span className="font-mono text-slate-300">
                  {r.revision_id} / {r.commit_sha}
                </span>
                : {r.reason}
              </li>
            ))}
          </ul>
        </>
      )}

      {open && (
        <Drawer title={`${open.kind} · ${open.id}`} onClose={() => setOpen(null)}>
          <p className="mb-3 text-sm text-slate-400">{open.summary}</p>
          <pre className="whitespace-pre-wrap break-all rounded bg-slate-900 p-3 font-mono text-xs text-slate-200">
            {open.raw === undefined ? 'The API did not include the raw record.' : JSON.stringify(open.raw, null, 2)}
          </pre>
        </Drawer>
      )}
    </Card>
  )
}
