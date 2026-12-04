import { api, API_BASE, USE_MOCKS } from '../../api'
import { usePoll } from '../../hooks/usePoll'
import { ROLES, type LongWindowAssumption, type Role } from '../../types'
import { Badge } from '../ui/Badge'
import { StatusDot, type DotState } from '../ui/StatusDot'

interface Props {
  role: Role
  onRole: (r: Role) => void
}

const ASSUMPTION: Record<LongWindowAssumption, string> = {
  clean_prior: 'Long window: clean prior',
  extrapolate: 'Long window: extrapolate',
}

export function TopBar({ role, onRole }: Props) {
  const ready = usePoll(api.readyz, 'readyz')
  const slo = usePoll(api.getSlo, 'slo')
  const apiState: DotState = ready.error ? 'down' : ready.data ? 'up' : 'unknown'
  const ai = ready.data?.checks?.ai
  const aiState: DotState = !ai ? 'unknown' : ai.toUpperCase().startsWith('UP') ? 'up' : 'down'
  const a = slo.data?.long_window_assumption
  const apiDetail = ready.error ? `${ready.error.error}: ${ready.error.message}` : ready.data?.profile ?? API_BASE

  return (
    <header className="flex flex-wrap items-center gap-x-5 gap-y-2 border-b border-slate-800 bg-slate-950 px-6 py-3">
      <div>
        <div className="text-sm font-semibold tracking-wide text-slate-100">CHA-BAGAN OPS AI</div>
        <div className="text-xs text-slate-500">Operator console · times in BST +06:00</div>
      </div>
      <div className="flex flex-wrap items-center gap-2">
        <Badge tone="info" title="Fixtures from fixtures/corrected/ are read as corrected by Section 17">
          Corrected reading — Section 17
        </Badge>
        {a && (
          <Badge tone="warn" title={slo.data?.long_window_assumption_meaning}>
            {ASSUMPTION[a]}
          </Badge>
        )}
        {USE_MOCKS && (
          <Badge tone="warn" title="Set VITE_USE_MOCKS=false to connect to the real API">
            mock mode
          </Badge>
        )}
      </div>
      <div className="ml-auto flex items-center gap-4">
        <StatusDot label="API" state={apiState} detail={apiDetail} />
        <StatusDot label="AI" state={aiState} detail={ai ?? 'not reported by /readyz'} />
        <label className="flex items-center gap-2 text-xs text-slate-400">
          Role
          <select
            value={role}
            onChange={(e) => onRole(e.target.value as Role)}
            className="rounded border border-slate-700 bg-slate-900 px-2 py-1 text-sm text-slate-100"
          >
            {ROLES.map((r) => (
              <option key={r}>{r}</option>
            ))}
          </select>
        </label>
      </div>
    </header>
  )
}
