import { createContext, useContext, type ReactNode } from 'react'
import { api, type ErrorInfo } from '../../api'
import { usePoll } from '../../hooks/usePoll'
import type { AgentStatus } from '../../types'

interface Ctx {
  status: AgentStatus | null
  /** Set when /agent/status fails (404 until the agent branch lands, network down, ...). */
  error: ErrorInfo | null
  refresh: () => void
}

const AgentCtx = createContext<Ctx>({ status: null, error: null, refresh: () => {} })

/** One shared poll of GET /agent/status for the header dot, the kill-switch banner and the agent panel. */
export function AgentProvider({ children }: { children: ReactNode }) {
  const p = usePoll(api.agentStatus, 'agent-status')
  return <AgentCtx.Provider value={{ status: p.error ? null : p.data, error: p.error, refresh: p.refresh }}>{children}</AgentCtx.Provider>
}

export const useAgent = () => useContext(AgentCtx)
