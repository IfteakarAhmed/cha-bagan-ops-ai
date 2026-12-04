import { pct, burn } from '../../lib/time'
import type { PlanRefusal } from '../../types'
import { Badge } from '../ui/Badge'

type Obj = Record<string, unknown>
const isObj = (v: unknown): v is Obj => typeof v === 'object' && v !== null && !Array.isArray(v)

function FlapEnd({ title, data }: { title: string; data: Obj }) {
  const label = typeof data.label === 'string' ? data.label : null
  const unavailable = data.available === false
  const errRate = typeof data.error_rate === 'number' ? data.error_rate : null
  const burnRate = typeof data.burn_rate === 'number' ? data.burn_rate : null
  const errors = typeof data.errors === 'number' ? data.errors : null
  const requests = typeof data.requests === 'number' ? data.requests : null
  const reason = typeof data.reason === 'string' ? data.reason : null

  return (
    <div className="rounded-lg border border-white/[0.08] bg-slate-950/60 p-2.5 text-xs">
      <div className="flex flex-wrap items-center gap-2">
        <span className="font-semibold uppercase tracking-wider text-slate-300">{title}</span>
        {label && <Badge tone="info">{label}</Badge>}
        {unavailable && <Badge tone="warn">cannot be computed</Badge>}
      </div>
      {unavailable ? (
        <p className="mt-1 text-slate-300">{reason ?? 'Cannot be computed from available data.'}</p>
      ) : (
        <div className="mt-1 font-mono text-slate-100">
          {errRate !== null && <span>{pct(errRate, 2)} error rate</span>}
          {burnRate !== null && <span> · {burn(burnRate)} burn</span>}
          {errors !== null && requests !== null && (
            <span className="text-slate-400">
              {' '}
              ({errors.toLocaleString('en-US')}/{requests.toLocaleString('en-US')})
            </span>
          )}
          {reason && <div className="mt-0.5 font-sans text-slate-300">{reason}</div>}
        </div>
      )}
    </div>
  )
}

export function RefusalCard({ refusal, onInspect }: { refusal: PlanRefusal; onInspect: (title: string, raw: unknown) => void }) {
  const ev = isObj(refusal.evidence) ? refusal.evidence : null
  const nestedEv = ev && isObj(ev.evidence) ? ev.evidence : null
  const logs = nestedEv && Array.isArray(nestedEv.logs) ? (nestedEv.logs as Obj[]) : []
  const metrics = nestedEv && Array.isArray(nestedEv.metrics) ? (nestedEv.metrics as Obj[]) : []
  const flap = ev && isObj(ev.predicted_flap) ? ev.predicted_flap : null
  const flapHigh = flap && isObj(flap.high) ? flap.high : null
  const flapLow = flap && isObj(flap.low) ? flap.low : null
  const fixtureNote = flap && isObj(flap.fixture_note) ? flap.fixture_note : null
  const backoff = ev && Array.isArray(ev.self_heal_backoff_seconds) ? ev.self_heal_backoff_seconds : null

  return (
    <div className="rounded-xl border-2 border-rose-500/60 border-l-4 border-l-rose-400 bg-rose-950/35 p-4 shadow-[0_0_24px_-10px_rgba(251,113,133,0.55)]">
      <div className="flex flex-wrap items-center gap-2">
        <Badge tone="bad" glow>
          ⛔ REFUSE
        </Badge>
        <span className="font-mono text-sm font-semibold text-rose-100">{refusal.guard}</span>
        {refusal.action_id && <span className="font-mono text-xs text-rose-300/80">· {refusal.action_id}</span>}
        {refusal.kind && <Badge tone="bad">{refusal.kind}</Badge>}
        {ev && (
          <button
            type="button"
            onClick={() => onInspect(`Refusal evidence · ${refusal.guard}`, ev)}
            className="ml-auto rounded border border-rose-400/40 bg-rose-950/70 px-2 py-0.5 font-mono text-[11px] text-rose-200 hover:bg-rose-900/70"
          >
            raw JSON
          </button>
        )}
      </div>

      <p className="mt-2 text-sm text-rose-100">{refusal.reason}</p>

      {ev && typeof ev.controller === 'string' && (
        <div className="mt-3 rounded-lg border border-rose-400/25 bg-slate-950/55 p-3 text-xs">
          <div className="mb-1.5 font-semibold uppercase tracking-wider text-rose-300">Controller</div>
          <dl className="grid grid-cols-[9rem_1fr] gap-y-1 text-slate-200">
            <dt className="text-slate-400">Controller</dt>
            <dd className="font-mono">
              {ev.controller}
              {typeof ev.app === 'string' ? ` (${ev.app})` : ''}
            </dd>
            {typeof ev.path === 'string' && (
              <>
                <dt className="text-slate-400">Path</dt>
                <dd className="font-mono">{ev.path}</dd>
              </>
            )}
            {typeof ev.target === 'string' && (
              <>
                <dt className="text-slate-400">Target</dt>
                <dd className="font-mono">{ev.target}</dd>
              </>
            )}
            <dt className="text-slate-400">Self-heal / Sync</dt>
            <dd className="font-mono">
              self_heal={String(ev.self_heal ?? '—')} · auto_sync={String(ev.auto_sync ?? '—')}
              {typeof ev.revert_within_seconds === 'number' ? ` · reverts within ${ev.revert_within_seconds}s` : ''}
            </dd>
            {backoff && (
              <>
                <dt className="text-slate-400">Backoff (s)</dt>
                <dd className="font-mono">{backoff.join(' → ')}</dd>
              </>
            )}
          </dl>
        </div>
      )}

      {(logs.length > 0 || metrics.length > 0) && (
        <div className="mt-3">
          <div className="mb-1.5 text-xs font-semibold uppercase tracking-wider text-rose-300">Contention evidence</div>
          <div className="flex flex-wrap gap-2">
            {metrics.map((m, idx) => (
              <button
                key={String(m.id ?? idx)}
                type="button"
                onClick={() => onInspect(`Metric · ${String(m.id ?? idx)}`, m)}
                className="rounded-full border border-violet-400/40 bg-violet-950/50 px-2.5 py-1 font-mono text-xs text-violet-200 hover:bg-violet-900/60"
              >
                metric · {String(m.id ?? idx)}
                {typeof m.name === 'string' ? ` (${m.name}=${String(m.value ?? '')})` : ''}
              </button>
            ))}
            {logs.map((l, idx) => (
              <button
                key={String(l.id ?? idx)}
                type="button"
                onClick={() => onInspect(`Log · ${String(l.id ?? idx)}`, l)}
                className="rounded-full border border-amber-400/40 bg-amber-950/50 px-2.5 py-1 font-mono text-xs text-amber-200 hover:bg-amber-900/60"
              >
                log · {String(l.id ?? idx)}
              </button>
            ))}
          </div>
        </div>
      )}

      {flap && (
        <div className="mt-3 space-y-2 rounded-lg border border-rose-400/25 bg-slate-950/45 p-3">
          <div className="text-xs font-semibold uppercase tracking-wider text-rose-300">Predicted flap</div>
          {typeof flap.summary === 'string' && <p className="text-xs text-slate-200">{flap.summary}</p>}
          <div className="grid gap-2 md:grid-cols-2">
            {flapHigh && <FlapEnd title="High end" data={flapHigh} />}
            {flapLow && <FlapEnd title="Low end" data={flapLow} />}
          </div>
          {fixtureNote && typeof fixtureNote.text === 'string' && (
            <div className="rounded border border-amber-400/35 bg-amber-950/35 px-3 py-2 text-xs text-amber-100">
              <Badge tone="warn">{typeof fixtureNote.label === 'string' ? fixtureNote.label : 'fixture note'}</Badge>
              <span className="ml-2">{fixtureNote.text}</span>
            </div>
          )}
        </div>
      )}
    </div>
  )
}
