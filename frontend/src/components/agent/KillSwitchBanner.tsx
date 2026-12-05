import { useAgent } from './AgentContext'
import { KillSwitchToggle } from './KillSwitchToggle'

/** Red banner under the header while the kill switch is on. Hidden when the status is unknown (never guessed). */
export function KillSwitchBanner() {
  const { status } = useAgent()
  const k = status?.autonomy.kill_switch
  if (!k) return null
  const fromConfig = status?.autonomy.kill_switch_source === 'config'
  return (
    <div role="alert" className="flex flex-wrap items-center gap-x-4 gap-y-2 border-b border-rose-400/60 bg-rose-700/90 px-6 py-3 text-white shadow-[0_8px_30px_-12px_rgba(244,63,94,0.8)]">
      <span className="text-lg" aria-hidden>⛔</span>
      <div className="min-w-0 flex-1">
        <div className="font-semibold">Kill switch is ON: every incident is at L0</div>
        <div className="text-sm text-rose-100">The agent can read and explain only. It will not propose or run anything until the switch is turned off.{fromConfig && ' It is set in config/agent.yaml, so it cannot be turned off from here.'}</div>
      </div>
      <KillSwitchToggle on locked={fromConfig ? 'Set in config/agent.yaml; edit the file to clear it' : null} />
    </div>
  )
}
