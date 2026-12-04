import { getOpsMode, type ErrorInfo } from '../../api'
import type { Readyz } from '../../types'
import { Badge, type Tone } from '../ui/Badge'
import { Card } from '../ui/Card'
import { ErrorNote } from '../ui/ErrorNote'

interface Props {
  readyz: Readyz | null
  error: ErrorInfo | null
}

type Obj = Record<string, unknown>
const isObj = (v: unknown): v is Obj => typeof v === 'object' && v !== null && !Array.isArray(v)

function checkMeta(val: string): { tone: Tone; icon: string } {
  const u = val.toUpperCase()
  if (u === 'UP' || u === 'WRITABLE' || u === 'ALLOWED' || u === 'READY' || u.startsWith('UP ')) return { tone: 'good', icon: '✓' }
  if (u === 'READ_ONLY' || u.includes('READ')) return { tone: 'warn', icon: '⏸' }
  if (u === 'DOWN' || u === 'REFUSED' || u === 'FAIL') return { tone: 'bad', icon: '⛔' }
  return { tone: 'neutral', icon: '•' }
}

export function PlatformHealthStrip({ readyz, error }: Props) {
  const detail = error && isObj(error.detail) ? error.detail : null
  const checks: [string, string][] = []

  if (readyz?.checks) {
    for (const [k, v] of Object.entries(readyz.checks)) {
      if (v !== undefined) checks.push([k, String(v)])
    }
  } else if (detail) {
    for (const k of ['database', 'event_store']) {
      if (typeof detail[k] === 'string') checks.push([k, detail[k] as string])
    }
  }

  const execution =
    readyz?.execution ??
    (detail && typeof detail.execution === 'string' ? detail.execution : null)

  const opsMode =
    getOpsMode() ??
    readyz?.mode ??
    (detail && typeof detail.mode === 'string' ? detail.mode : null)

  const stale = !!error && !!readyz

  return (
    <Card
      title="Platform health"
      aside={
        <div className="flex flex-wrap items-center gap-2">
          {opsMode && (
            <Badge tone="warn" glow title="Reported via X-Ops-Mode header or /readyz mode">
              ⏸ X-Ops-Mode: {opsMode}
            </Badge>
          )}
          {readyz?.profile && <span className="font-mono text-xs text-slate-400">profile: {readyz.profile}</span>}
        </div>
      }
    >
      <div className="space-y-3">
        <ErrorNote error={error} />

        {/* Real /readyz checks */}
        <div className={`flex flex-wrap items-center gap-2.5 transition-opacity ${stale ? 'opacity-60' : ''}`}>
          {checks.map(([name, value]) => {
            const m = checkMeta(value)
            return (
              <div key={name} className="flex items-center gap-2 rounded-lg border border-white/[0.08] bg-white/[0.03] px-3 py-1.5 text-xs">
                <span className="font-mono text-slate-400">{name}</span>
                <Badge tone={m.tone} glow={m.tone === 'bad'}>
                  {m.icon} {value}
                </Badge>
              </div>
            )
          })}

          {execution && (
            <div className="flex items-center gap-2 rounded-lg border border-white/[0.08] bg-white/[0.03] px-3 py-1.5 text-xs">
              <span className="font-mono text-slate-400">execution</span>
              <Badge tone={checkMeta(execution).tone} glow={checkMeta(execution).tone === 'bad'}>
                {checkMeta(execution).icon} {execution}
              </Badge>
            </div>
          )}

          {checks.length === 0 && !execution && !error && (
            <span className="text-xs text-slate-400">Checking /readyz…</span>
          )}
        </div>

        {/* Mock-only worker / queue / action counters (no API endpoint yet) */}
        <div className="flex flex-wrap items-center gap-3 border-t border-white/[0.07] pt-3 text-xs">
          <Badge tone="warn">mock</Badge>
          <span className="text-slate-400">
            Worker: <span className="font-mono text-emerald-300">✓ idle (1)</span>
          </span>
          <span className="text-slate-400">
            Outbox queue: <span className="font-mono text-slate-200">0 pending · oldest n/a</span>
          </span>
          <span className="text-slate-400">
            Actions: <span className="font-mono text-emerald-300">✓ 0 succeeded</span> ·{' '}
            <span className="font-mono text-rose-300">⛔ 0 failed</span>
          </span>
        </div>
      </div>
    </Card>
  )
}
