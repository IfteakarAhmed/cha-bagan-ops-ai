import { SEVERITIES, STATUSES } from '../../types'

export interface IncidentFilters {
  severity: string
  status: string
  service: string
}

function Select({ label, value, options, onChange }: { label: string; value: string; options: readonly string[]; onChange: (v: string) => void }) {
  return (
    <label className="flex items-center gap-2 text-xs text-slate-400">
      {label}
      <select value={value} onChange={(e) => onChange(e.target.value)} className="rounded border border-slate-700 bg-slate-900 px-2 py-1 text-sm text-slate-100">
        <option value="">All</option>
        {options.map((o) => (
          <option key={o}>{o}</option>
        ))}
      </select>
    </label>
  )
}

export function Filters({ value, services, onChange }: { value: IncidentFilters; services: string[]; onChange: (f: IncidentFilters) => void }) {
  return (
    <div className="flex flex-wrap gap-4">
      <Select label="Severity" value={value.severity} options={SEVERITIES} onChange={(severity) => onChange({ ...value, severity })} />
      <Select label="Status" value={value.status} options={STATUSES} onChange={(status) => onChange({ ...value, status })} />
      <Select label="Service" value={value.service} options={services} onChange={(service) => onChange({ ...value, service })} />
    </div>
  )
}
