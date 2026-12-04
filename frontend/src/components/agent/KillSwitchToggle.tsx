import { useState } from 'react'
import { api, getRole, toErrorInfo } from '../../api'
import { roleBlock } from '../../lib/perms'
import { useToast } from '../ui/Toast'
import { useAgent } from './AgentContext'

/** Turns the global kill switch on (two clicks, because it stops every agent) or off (one click). */
export function KillSwitchToggle({ on, locked = null, className = '' }: { on: boolean; locked?: string | null; className?: string }) {
  const toast = useToast()
  const agent = useAgent()
  const [busy, setBusy] = useState(false)
  const [confirm, setConfirm] = useState(false)
  const blocked = roleBlock(getRole(), 'kill_switch') ?? locked

  async function set(enabled: boolean) {
    setBusy(true)
    try {
      await api.setKillSwitch(enabled, enabled ? 'Kill switch pressed from the console' : 'Kill switch released from the console')
      toast.success(enabled ? 'Kill switch is ON. Every incident is at L0.' : 'Kill switch is off.')
      agent.refresh()
    } catch (e) {
      toast.error(`Kill switch change failed: ${toErrorInfo(e).message}`)
    } finally {
      setBusy(false)
      setConfirm(false)
    }
  }

  if (!on && confirm) {
    return (
      <span className={`inline-flex items-center gap-2 text-xs ${className}`}>
        <span className="text-rose-200">Stop the agent on every incident?</span>
        <button type="button" disabled={busy} onClick={() => void set(true)} className="rounded border border-rose-400/60 bg-rose-700 px-2.5 py-1 font-semibold text-white hover:bg-rose-600 disabled:opacity-40">
          {busy ? 'Stopping…' : 'Yes, stop it'}
        </button>
        <button type="button" disabled={busy} onClick={() => setConfirm(false)} className="text-slate-300 underline decoration-dotted hover:text-white">
          Cancel
        </button>
      </span>
    )
  }
  return (
    <button
      type="button"
      disabled={busy || blocked !== null}
      title={blocked ?? (on ? 'Let the agent work again at the level set on each incident' : 'Drop every incident to L0 right now')}
      onClick={() => (on ? void set(false) : setConfirm(true))}
      className={
        on
          ? `rounded-lg border border-white/40 bg-white/10 px-3 py-1.5 text-sm font-semibold text-white hover:bg-white/20 disabled:cursor-not-allowed disabled:opacity-40 ${className}`
          : `rounded-lg border border-rose-400/50 bg-rose-950/50 px-3 py-1.5 text-sm font-medium text-rose-200 hover:bg-rose-900/60 disabled:cursor-not-allowed disabled:opacity-40 ${className}`
      }
    >
      {busy ? 'Working…' : on ? 'Turn kill switch off' : 'Kill switch'}
    </button>
  )
}
