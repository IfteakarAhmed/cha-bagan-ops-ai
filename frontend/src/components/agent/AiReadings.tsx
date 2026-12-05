import { citedIds, needsManualReview, readingSource, readingText, TASK_TITLE, uncertaintyNote, type Assessment } from '../../lib/agent'
import type { AiAssessment } from '../../types'
import { Badge, type Tone } from '../ui/Badge'

const STATUS: Record<string, { tone: Tone; label: string }> = {
  accepted: { tone: 'good', label: 'accepted' },
  rejected: { tone: 'bad', label: 'rejected' },
  unavailable: { tone: 'warn', label: 'unavailable' },
  not_applicable: { tone: 'neutral', label: 'not applicable' },
}

const list = (v: unknown): string[] => (Array.isArray(v) ? v.filter((x): x is string => typeof x === 'string') : typeof v === 'string' && v.trim() ? [v] : [])

function Narrative({ o }: { o: Record<string, unknown> }) {
  const parts: [string, string[]][] = [
    ['Known', list(o.known)],
    ['Not known', list(o.not_known)],
    ['Do next', list(o.do_next)],
  ]
  return (
    <div className="space-y-1.5 text-sm text-slate-200">
      {parts.map(([k, v]) =>
        v.length === 0 ? null : (
          <div key={k}>
            <span className="text-xs font-semibold uppercase tracking-wider text-slate-400">{k}: </span>
            {v.join(' ')}
          </div>
        ),
      )}
    </div>
  )
}

function Card({ item }: { item: Assessment }) {
  const a: AiAssessment = item.a
  const st = STATUS[a.status] ?? { tone: 'neutral' as Tone, label: a.status }
  const ids = citedIds(a)
  const reading = readingText(a)
  const unsure = uncertaintyNote(a)
  const source = readingSource(a)
  const failed = a.status === 'unavailable' || a.status === 'rejected'
  const disagree = a.comparison === 'disagree'
  return (
    <li className={`rounded-lg border p-3 text-sm ${failed || disagree ? 'border-amber-400/40 bg-amber-950/20' : 'border-white/[0.08] bg-white/[0.02]'}`}>
      <div className="flex flex-wrap items-center gap-2">
        <span className="font-semibold text-slate-100">{TASK_TITLE[a.task] ?? a.task}</span>
        <Badge tone={st.tone}>{st.label}</Badge>
        <Badge tone={source === 'rules fallback' ? 'warn' : 'info'} title="Who produced this reading">
          {source}
        </Badge>
        {a.comparison && a.comparison !== 'not_compared' && (
          <Badge tone={disagree ? 'warn' : 'neutral'} title="The model's reading compared with the rules' reading">
            {a.comparison === 'agree' ? 'agrees with rules' : disagree ? 'disagrees with rules' : a.comparison}
          </Badge>
        )}
      </div>

      {failed && (
        <p className="mt-2 font-medium text-amber-100">
          {a.status === 'rejected' ? `AI reply rejected by the ${a.rejected_by ?? 'output'} guardrail - manual review` : 'AI unavailable - manual review'}
          {a.reason ? <span className="font-normal text-amber-200/90">. {a.reason}</span> : null}
        </p>
      )}
      {failed && <p className="mt-1 text-xs text-slate-400">The rules' own reading stands. Nothing here was decided by a model.</p>}

      {disagree && (
        <p className="mt-2 text-amber-100">
          Model says <b>{a.model_reading ?? '?'}</b>, rules say <b>{a.rules_reading_value ?? '?'}</b>. A person must review. The rules' result is unchanged.
        </p>
      )}

      {reading && <p className="mt-2 text-slate-100">{reading}</p>}
      {a.rules_reading_value && !disagree && (
        <p className="mt-1 text-slate-300">
          <span className="text-xs font-semibold uppercase tracking-wider text-slate-400">Rules' reading: </span>
          {a.rules_reading_value}
        </p>
      )}
      {a.task === 'operator_narrative' && a.output && <div className="mt-2"><Narrative o={a.output} /></div>}
      {unsure && (
        <p className="mt-1.5 text-slate-300">
          <span className="text-xs font-semibold uppercase tracking-wider text-slate-400">Uncertainty: </span>
          {unsure}
        </p>
      )}
      {ids.length > 0 && (
        <div className="mt-2 flex flex-wrap items-center gap-1.5">
          <span className="text-xs text-slate-400">Cited:</span>
          {ids.map((id) => (
            <span key={id} className="rounded border border-sky-400/35 bg-sky-950/50 px-1.5 py-0.5 font-mono text-[11px] text-sky-200">
              {id}
            </span>
          ))}
        </div>
      )}
      {a.status === 'not_applicable' && a.note && <p className="mt-1.5 text-slate-400">{a.note}</p>}
      {needsManualReview(a) && !failed && !disagree && <p className="mt-1.5 text-xs text-amber-200">Marked for manual review.</p>}
    </li>
  )
}

/** The advisory language-model readings stored as ai_assessment events (C3). They never decide; the rules do. */
export function AiReadings({ items, languageModelConfigured }: { items: Assessment[]; languageModelConfigured: boolean | null }) {
  return (
    <div>
      <h3 className="mb-1.5 text-xs font-semibold uppercase tracking-[0.12em] text-slate-400">What the AI read (advisory only, the rules decide)</h3>
      {items.length === 0 ? (
        <p className="text-sm text-slate-400">
          {languageModelConfigured === false
            ? 'No language model is configured, so there are no AI readings. The rules decide everything.'
            : 'No AI readings are recorded for this incident yet. They appear after the agent runs with a language model.'}
        </p>
      ) : (
        <ul className="space-y-2">
          {items.map((it) => (
            <Card key={it.eventId} item={it} />
          ))}
        </ul>
      )}
    </div>
  )
}
