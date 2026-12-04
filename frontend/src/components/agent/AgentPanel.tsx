import { useState } from 'react'
import { api, getRole, toErrorInfo, type ErrorInfo } from '../../api'
import { AUTONOMY, autonomyNote, effectiveLevel, isLevel, latestAssessments, outcomeMeta } from '../../lib/agent'
import { roleBlock } from '../../lib/perms'
import type { AgentRunResult, AgentStep, AutonomyLevel, HistoryEvent, IncidentDetail } from '../../types'
import { Badge, type Tone } from '../ui/Badge'
import { Button } from '../ui/Button'
import { Card } from '../ui/Card'
import { ErrorNote } from '../ui/ErrorNote'
import { useToast } from '../ui/Toast'
import { AiReadings } from './AiReadings'
import { useAgent } from './AgentContext'
import { KillSwitchToggle } from './KillSwitchToggle'

const decisionTone = (o?: string | null): Tone => {
  const v = (o ?? '').toLowerCase()
  if (['pass', 'passed', 'ok', 'accepted', 'allow', 'allowed'].includes(v)) return 'good'
  if (['hold', 'held', 'skipped'].includes(v)) return 'warn'
  return v ? 'bad' : 'neutral'
}

function Step({ s, n }: { s: AgentStep; n: number }) {
  const meta = [s.duration_ms != null ? `${s.duration_ms} ms` : null, s.tokens ? `${s.tokens} tokens` : null].filter(Boolean).join(' · ')
  return (
    <li className="rounded-lg border border-white/[0.07] bg-slate-950/50 p-3 text-sm">
      <div className="flex flex-wrap items-center gap-2">
        <span className="font-mono text-xs text-slate-500">{s.step ?? n}</span>
        {s.kind && <Badge tone="info">{s.kind}</Badge>}
        {s.tool && <span className="font-mono font-semibold text-sky-200">{s.tool}</span>}
        {s.adapter && <span className="text-xs text-slate-400">{s.adapter}</span>}
        {s.rejected_by && <Badge tone="bad" title="A guardrail rejected this step's output">rejected by {s.rejected_by}</Badge>}
        {meta && <span className="ml-auto text-xs text-slate-500">{meta}</span>}
      </div>
      {s.summary && <p className="mt-1.5 text-slate-300">{s.summary}</p>}
      {s.guardrails && s.guardrails.length > 0 && (
        <ul className="mt-2 flex flex-wrap gap-1.5">
          {s.guardrails.map((g, idx) => (
            <li key={idx}>
              <Badge tone={decisionTone(g.outcome)} title={g.reason ?? undefined}>
                {g.layer}: {g.outcome}
              </Badge>
            </li>
          ))}
        </ul>
      )}
    </li>
  )
}

interface Props {
  incident: IncidentDetail
  events: HistoryEvent[]
  onUpdated: () => void
}

/** "Let the agent propose a plan", the AI readings, the autonomy level and the kill switch, for one incident. */
export function AgentPanel({ incident: i, events, onUpdated }: Props) {
  const toast = useToast()
  const agent = useAgent()
  const role = getRole()
  const [running, setRunning] = useState(false)
  const [savingLevel, setSavingLevel] = useState<string | null>(null)
  const [result, setResult] = useState<AgentRunResult | null>(null)
  const [error, setError] = useState<ErrorInfo | null>(null)
  // Level just set from this page. Valid only until the next history event arrives; then the recorded autonomy_changed event wins.
  const [chosen, setChosen] = useState<{ atEvents: number; level: AutonomyLevel } | null>(null)

  const killed = agent.status?.autonomy.kill_switch === true
  const local = chosen && chosen.atEvents === events.length ? chosen.level : null
  const level: AutonomyLevel | null = killed ? 'L0' : (local ?? effectiveLevel(agent.status, events))
  const canRun = i.status === 'ATTRIBUTED' || i.status === 'PLANNING'

  const runBlock =
    roleBlock(role, 'agent_run') ??
    (agent.error ? 'The agent is unavailable right now' : null) ??
    (canRun ? null : i.status === 'ATTRIBUTING' || i.status === 'DETECTED' ? 'Wait until the cause is attributed' : 'The agent runs once the cause is attributed, before a plan is running')
  const levelBlock = roleBlock(role, 'set_autonomy') ?? (killed ? 'The kill switch holds every incident at L0' : null)
  const explainOnly = level === 'L0'

  async function run() {
    setRunning(true)
    setError(null)
    try {
      const r = await api.agentRun(i.incident_id)
      setResult(r)
      toast.success(`The agent finished: ${outcomeMeta(r.outcome).label}.`)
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
      setChosen({ atEvents: events.length, level: isLevel(r.autonomy) ? r.autonomy : next })
      toast.success(`Autonomy is now ${next} for ${i.incident_id}.${r.note ? ` ${r.note}` : ''}`)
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
  const om = result ? outcomeMeta(result.outcome) : null
  const assessments = latestAssessments(events)
  const lmConfigured = agent.status ? agent.status.adapter.configured === 'llm' : null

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
            <Button disabled={running || runBlock !== null} title={runBlock ?? 'The agent reads the evidence and proposes a plan; the safety chain still decides what may run'} onClick={() => void run()} className="px-5 py-2.5 text-base font-semibold">
              {running ? 'The agent is working…' : explainOnly ? 'Let the agent explain (no plan at L0)' : 'Let the agent propose a plan'}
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
            <div className="flex flex-wrap items-center gap-2">
              <span className="text-xs font-semibold uppercase tracking-wider text-sky-300">What the agent did</span>
              {om && <Badge tone={om.tone}>{om.label}</Badge>}
              <Badge tone={result.adapter.in_use === 'llm' ? 'info' : 'neutral'} title="Who answered during this run">
                {result.adapter.in_use === 'llm' ? 'language model' : result.adapter.fallback_active ? 'rules fallback' : result.adapter.in_use === 'rules' ? 'rules, no language model' : result.adapter.in_use}
              </Badge>
              <Badge tone="neutral">at {result.autonomy.level}</Badge>
            </div>
            <p className="whitespace-pre-line text-sm leading-relaxed text-slate-100">{result.what_i_did}</p>
            {result.adapter.fallback_active && result.adapter.fallback_reason && (
              <p className="text-sm text-amber-200">Language model not used: {result.adapter.fallback_reason}</p>
            )}
            {result.flags.length > 0 && (
              <div className="rounded-lg border border-rose-500/40 bg-rose-950/30 p-3 text-sm text-rose-100">
                <b>Suspected instructions in untrusted text were ignored and flagged:</b>
                <ul className="mt-1 list-disc space-y-0.5 pl-5">
                  {result.flags.map((f, idx) => (
                    <li key={idx}>
                      {f.source ?? 'input'} <span className="font-mono text-xs">({f.pattern})</span>
                      {f.excerpt ? <span className="text-rose-200/80">: "{f.excerpt}"</span> : null}
                    </li>
                  ))}
                </ul>
              </div>
            )}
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

        <AiReadings items={assessments} languageModelConfigured={lmConfigured} />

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
