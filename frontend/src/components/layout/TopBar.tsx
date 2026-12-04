import { api, API_BASE, USE_MOCKS } from '../../api'
import { usePoll } from '../../hooks/usePoll'
import { useAgent } from '../agent/AgentContext'
import { agentBadge } from '../../lib/agent'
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
  const agent = useAgent()
  const ai = agentBadge(agent.status, agent.error)
  const a = slo.data?.long_window_assumption
  const apiDetail = ready.error ? `${ready.error.error}: ${ready.error.message}` : ready.data?.profile ?? API_BASE

  return (
    <header className="flex flex-wrap items-center gap-x-5 gap-y-2 border-b border-white/[0.08] bg-slate-950/75 px-6 py-3.5 shadow-[0_8px_30px_-16px_rgba(0,0,0,0.9)] backdrop-blur-2xl">
      <div>
        <div className="bg-gradient-to-r from-slate-50 via-sky-100 to-slate-200 bg-clip-text text-base font-bold tracking-[0.06em] text-transparent">
          CHA-BAGAN OPS AI
        </div>
        <div className="text-xs text-slate-400">Operator console · times in BST +06:00</div>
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
      <div className="ml-auto flex items-center gap-5">
        <StatusDot label="API" state={apiState} detail={apiDetail} />
        <StatusDot label={ai.label} state={ai.state} detail={ai.detail} />
        <label className="flex items-center gap-2 text-xs font-medium text-slate-300">
          Role
          <select
            value={role}
            onChange={(e) => onRole(e.target.value as Role)}
            className="rounded-lg border border-white/15 bg-slate-900/80 px-2.5 py-1.5 text-sm text-slate-100 transition-colors hover:border-sky-400/50 focus:border-sky-400 focus:outline-none"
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
