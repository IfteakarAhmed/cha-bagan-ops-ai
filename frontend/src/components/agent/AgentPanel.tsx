import { useState } from 'react'
import { api, getRole, toErrorInfo, type ErrorInfo } from '../../api'
import { AUTONOMY, autonomyNote, isLevel } from '../../lib/agent'
import { roleBlock } from '../../lib/perms'
import type { AgentRunResult, AgentStep, AutonomyLevel, IncidentDetail } from '../../types'
import { Badge, type Tone } from '../ui/Badge'
import { Button } from '../ui/Button'
import { Card } from '../ui/Card'
import { ErrorNote } from '../ui/ErrorNote'
import { useToast } from '../ui/Toast'
import { useAgent } from './AgentContext'
import { KillSwitchToggle } from './KillSwitchToggle'

const stepTone = (o?: string | null): Tone => {
  const v = (o ?? '').toLowerCase()
  if (['ok', 'done', 'accepted', 'passed', 'pass'].includes(v)) return 'good'
  if (['held', 'hold', 'skipped'].includes(v)) return 'warn'
  if (['rejected', 'refused', 'refuse', 'error', 'failed', 'blocked'].includes(v)) return 'bad'
  return 'neutral'
}

function Step({ s, n }: { s: AgentStep; n: number }) {
  const text = s.reasoning_summary ?? s.summary
  const meta = [s.duration_ms != null ? `${s.duration_ms} ms` : null, s.tokens != null ? `${s.tokens} tokens` : null].filter(Boolean).join(' · ')
  return (
    <li className="rounded-lg border border-white/[0.07] bg-slate-950/50 p-3 text-sm">
      <div className="flex flex-wrap items-center gap-2">
        <span className="font-mono text-xs text-slate-500">{s.index ?? n}</span>
        <span className="font-mono font-semibold text-sky-200">{s.tool ?? 'step'}</span>
        {s.outcome && <Badge tone={stepTone(s.outcome)}>{s.outcome}</Badge>}
        {s.guardrail && <Badge tone="info" title="Guardrail decision recorded for this step">{s.guardrail}</Badge>}
        {meta && <span className="ml-auto text-xs text-slate-500">{meta}</span>}
      </div>
      {text && <p className="mt-1.5 text-slate-300">{text}</p>}
    </li>
  )
}

/** "Let the agent propose a plan", the autonomy level and the kill switch, for one incident. */
export function AgentPanel({ incident: i, onUpdated }: { incident: IncidentDetail; onUpdated: () => void }) {
  const toast = useToast()
  const agent = useAgent()
  const role = getRole()
  const [running, setRunning] = useState(false)
  const [savingLevel, setSavingLevel] = useState<string | null>(null)
  const [result, setResult] = useState<AgentRunResult | null>(null)
  const [error, setError] = useState<ErrorInfo | null>(null)
  // Level set from this page; the server value (incident.autonomy_level) wins again once it changes.
  const [chosen, setChosen] = useState<{ from: string | null | undefined; level: AutonomyLevel } | null>(null)

  const killed = agent.status?.kill_switch === true
  const reported = isLevel(i.autonomy_level) ? i.autonomy_level : isLevel(agent.status?.autonomy_default) ? agent.status.autonomy_default : null
  const local = chosen && chosen.from === i.autonomy_level ? chosen.level : null
  const level: AutonomyLevel | null = killed ? 'L0' : (local ?? reported)
  const canPropose = i.status === 'ATTRIBUTED' || i.status === 'PLANNING'

  const runBlock =
    roleBlock(role, 'plan') ??
    (agent.error ? 'The agent is unavailable right now' : null) ??
    (killed ? 'The kill switch is on' : null) ??
    (level === 'L0' ? 'At L0 the agent cannot propose. Raise the level to L1 or higher' : null) ??
    (canPropose ? null : i.status === 'ATTRIBUTING' || i.status === 'DETECTED' ? 'Wait until the cause is attributed' : 'A plan can only be proposed once the cause is attributed and before one is running')
  const levelBlock = roleBlock(role, 'agent_control') ?? (killed ? 'The kill switch holds every incident at L0' : null)

  async function run() {
    setRunning(true)
    setError(null)
    try {
      const r = await api.agentRun(i.incident_id)
      setResult(r)
      toast.success('The agent finished. See what it did below.')
      onUpdated()
    } catch (e) {
      const info = toErrorInfo(e)
      setError(info)
      toast.error(`The agent could not run: ${info.message}`)
    } finally {
      setRunning(false)
    }
  }

  async function pick(next: AutonomyLevel) {
    if (next === level || levelBlock) return
    setSavingLevel(next)
    setError(null)
    try {
      const r = await api.setAutonomy(i.incident_id, next, `Autonomy set to ${next} from the console`)
      setChosen({ from: i.autonomy_level, level: isLevel(r.autonomy_level) ? r.autonomy_level : next })
      toast.success(`Autonomy is now ${next} for ${i.incident_id}.`)
      onUpdated()
    } catch (e) {
      const info = toErrorInfo(e)
      setError(info)
      toast.error(`Autonomy change failed: ${info.message}`)
    } finally {
      setSavingLevel(null)
    }
  }

  const note = autonomyNote(level)
  const steps = result?.steps ?? []

  return (
    <Card
      title="Agent"
      aside={
        <div className="flex items-center gap-3">
          {killed && <Badge tone="bad" glow>kill switch ON</Badge>}
          {!killed && agent.status && <KillSwitchToggle on={false} />}
        </div>
      }
    >
      <div className="space-y-5">
        <div>
          <div className="flex flex-wrap items-center gap-4">
            <Button disabled={running || runBlock !== null} title={runBlock ?? 'The agent looks at the evidence and proposes a plan; the safety chain still decides what may run'} onClick={() => void run()} className="px-5 py-2.5 text-base font-semibold">
              {running ? 'The agent is working…' : 'Let the agent propose a plan'}
            </Button>
            {running && (
              <span className="flex items-center gap-2 text-sm text-slate-300" role="status">
                <span className="h-2 w-2 animate-pulse rounded-full bg-sky-300" />
                Reading evidence and checking the safety rules
              </span>
            )}
            {!running && runBlock && <span className="text-xs text-amber-200">{runBlock}.</span>}
          </div>
          {note && <p className="mt-2 text-sm text-slate-300">{note}</p>}
        </div>

        <ErrorNote error={error} />

        {result && (
          <div className="space-y-3 rounded-xl border border-sky-400/30 bg-sky-950/20 p-4" aria-live="polite">
            <div className="text-xs font-semibold uppercase tracking-wider text-sky-300">What the agent did</div>
            <p className="whitespace-pre-line text-sm leading-relaxed text-slate-100">{result.what_i_did}</p>
            {result.stopped_by && <p className="text-sm text-amber-200">Stopped by: {result.stopped_by}</p>}
            {steps.length > 0 && (
              <details className="group">
                <summary className="cursor-pointer select-none text-sm font-medium text-slate-300 hover:text-white">
                  <span className="mr-2 inline-block text-slate-500 transition-transform group-open:rotate-90">▸</span>
                  Show the {steps.length} step{steps.length === 1 ? '' : 's'}
                </summary>
                <ol className="mt-3 space-y-2">
                  {steps.map((s, idx) => (
                    <Step key={idx} s={s} n={idx + 1} />
                  ))}
                </ol>
              </details>
            )}
          </div>
        )}

        <fieldset disabled={savingLevel !== null} className="space-y-2">
          <legend className="mb-1 text-xs font-semibold uppercase tracking-[0.12em] text-slate-400">
            Autonomy for this incident{level ? ` · now ${level}` : ' · not reported'}
          </legend>
          {AUTONOMY.map((a) => {
            const on = level === a.level
            return (
              <label
                key={a.level}
                title={levelBlock ?? `Set ${a.level}`}
                className={`flex cursor-pointer items-start gap-3 rounded-lg border px-3 py-2 text-sm transition-colors ${
                  on ? 'border-sky-400/60 bg-sky-950/40' : 'border-white/[0.08] bg-white/[0.02] hover:bg-white/[0.05]'
                } ${levelBlock ? 'cursor-not-allowed opacity-60' : ''}`}
              >
                <input type="radio" name={`autonomy-${i.incident_id}`} className="mt-1" checked={on} disabled={levelBlock !== null} onChange={() => void pick(a.level)} />
                <span>
                  <span className="font-mono font-semibold text-slate-100">{a.level}</span>
                  <span className="ml-2 font-medium text-slate-200">{a.name}</span>
                  {savingLevel === a.level && <span className="ml-2 text-xs text-sky-300">saving…</span>}
                  <span className="block text-xs text-slate-400">{a.meaning}</span>
                </span>
              </label>
            )
          })}
          {levelBlock && <p className="text-xs text-amber-200">{levelBlock}.</p>}
        </fieldset>
      </div>
    </Card>
  )
}
