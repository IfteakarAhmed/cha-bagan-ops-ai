import { useState } from 'react'
import { api, toErrorInfo, type ErrorInfo } from '../../api'
import { usePoll } from '../../hooks/usePoll'
import { pct } from '../../lib/time'
import type { LongWindowAssumption, Recomputed, ServiceSlo, SloConfig } from '../../types'
import { Button } from '../ui/Button'
import { Card } from '../ui/Card'
import { ErrorNote } from '../ui/ErrorNote'
import { RecomputeResult } from './RecomputeResult'

interface Draft {
  service: string
  objectivePct: string
  windowDays: string
  exclusions: Record<string, boolean>
  assumption: LongWindowAssumption
}

const fromConfig = (c: SloConfig, svc: ServiceSlo): Draft => ({
  service: svc.service,
  objectivePct: String(+(svc.objective * 100).toFixed(4)),
  windowDays: String(svc.window_days),
  exclusions: Object.fromEntries(c.exclusions.map((e) => [e.id, e.enabled])),
  assumption: c.long_window_assumption,
})

const field = 'rounded border border-slate-700 bg-slate-900 px-2 py-1 text-sm text-slate-100'

export function SloConfigPage() {
  const slo = usePoll(api.getSlo, 'slo')
  const [selectedService, setSelectedService] = useState<string | null>(null)
  const [draft, setDraft] = useState<Draft | null>(null)
  const [rows, setRows] = useState<Recomputed[] | null>(null)
  const [error, setError] = useState<ErrorInfo | string | null>(null)
  const [saving, setSaving] = useState(false)

  const cfg = slo.data
  if (!cfg) return <ErrorNote error={slo.error} />
  if (cfg.services.length === 0) {
    return (
      <Card title="SLO configuration">
        <p className="text-sm text-slate-500">No services configured in /slo.</p>
      </Card>
    )
  }

  const svc = cfg.services.find((s) => s.service === selectedService) ?? cfg.services[0]
  const d = draft && draft.service === svc.service ? draft : fromConfig(cfg, svc)
  const edit = (p: Partial<Draft>) => setDraft({ ...d, ...p })

  async function save() {
    const objective = Number(d.objectivePct) / 100
    const windowDays = Number(d.windowDays)
    if (d.objectivePct.trim() === '' || !Number.isFinite(objective) || !(objective > 0 && objective < 1)) {
      setError('Objective must be a percentage between 0 and 100 (exclusive), for example 99.9.')
      return
    }
    if (d.windowDays.trim() === '' || !Number.isInteger(windowDays) || windowDays <= 0) {
      setError('Budget window must be a positive whole number of days.')
      return
    }
    setSaving(true)
    setError(null)
    try {
      const res = await api.putSlo({
        service: svc.service,
        objective,
        window_days: windowDays,
        exclusions: d.exclusions,
        long_window_assumption: d.assumption,
      })
      setRows(res.recomputed)
      setDraft(null)
      slo.refresh()
    } catch (e) {
      setError(toErrorInfo(e))
    } finally {
      setSaving(false)
    }
  }

  return (
    <div className="space-y-4">
      <ErrorNote error={slo.error} />
      <Card
        title={`SLO · ${svc.service}`}
        aside={
          <div className="flex items-center gap-3">
            {cfg.services.length > 1 && (
              <select
                value={svc.service}
                onChange={(e) => {
                  setSelectedService(e.target.value)
                  setDraft(null)
                }}
                className="rounded border border-slate-700 bg-slate-900 px-2 py-0.5 text-xs text-slate-100"
              >
                {cfg.services.map((s) => (
                  <option key={s.service} value={s.service}>
                    {s.service}
                  </option>
                ))}
              </select>
            )}
            <span className="text-xs text-slate-500">
              measured at {svc.measured_at} · {svc.budgeting_method}
            </span>
          </div>
        }
      >
        <div className="grid gap-5 md:grid-cols-2">
          <div className="space-y-3">
            <label className="block text-sm text-slate-300">
              Objective (%)
              <input className={`${field} ml-3 w-28`} inputMode="decimal" value={d.objectivePct} onChange={(e) => edit({ objectivePct: e.target.value })} />
              <span className="ml-2 text-xs text-slate-500">error budget {pct(1 - Number(d.objectivePct) / 100, 3)}</span>
            </label>
            <label className="block text-sm text-slate-300">
              Budget window (days)
              <input className={`${field} ml-3 w-20`} inputMode="numeric" value={d.windowDays} onChange={(e) => edit({ windowDays: e.target.value })} />
            </label>
            <label className="block text-sm text-slate-300">
              Long-window assumption
              <select className={`${field} ml-3`} value={d.assumption} onChange={(e) => edit({ assumption: e.target.value as LongWindowAssumption })}>
                <option value="clean_prior">clean_prior (corrected reading)</option>
                <option value="extrapolate">extrapolate (Part I reading)</option>
              </select>
            </label>
          </div>
          <fieldset>
            <legend className="mb-1 text-sm text-slate-300">Exclusion rules</legend>
            {cfg.exclusions.map((r) => (
              <label key={r.id} className="flex items-start gap-2 py-1 text-sm text-slate-300">
                <input type="checkbox" className="mt-1" checked={d.exclusions[r.id] ?? r.enabled} onChange={(e) => edit({ exclusions: { ...d.exclusions, [r.id]: e.target.checked } })} />
                <span>
                  <span className="font-mono">{r.id}</span>
                  <span className="block text-xs text-slate-500">{r.description}</span>
                </span>
              </label>
            ))}
          </fieldset>
        </div>
        <div className="mt-4 flex items-center gap-3">
          <Button disabled={saving} onClick={() => void save()}>
            {saving ? 'Saving…' : 'Save and recompute'}
          </Button>
          {draft && (
            <button className="text-sm text-slate-400 hover:text-slate-200" onClick={() => setDraft(null)}>
              Discard changes
            </button>
          )}
        </div>
        <div className="mt-3">
          <ErrorNote error={error} />
        </div>
      </Card>
      <Card title="Burn-rate ladder">
        <ul className="grid gap-2 text-xs text-slate-300 sm:grid-cols-4">
          {cfg.burn_rate_ladder.map((t) => (
            <li key={t.tier} className="rounded border border-slate-800 p-2 font-mono">
              tier {t.tier}: {t.long} + {t.short} ≥ {t.factor}× → {t.action}
            </li>
          ))}
        </ul>
      </Card>
      {rows && <RecomputeResult rows={rows} />}
    </div>
  )
}
