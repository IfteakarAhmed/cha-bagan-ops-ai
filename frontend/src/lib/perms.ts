// Who may do what (docs/API-CONTRACT.md section 1). The server is the authority; the UI only uses this
// to disable buttons with a clear reason instead of letting the user hit a 403.
// agent_run, set_autonomy and kill_switch follow config/roles.yaml (C2).
export const PERMS: Record<string, string[]> = {
  'SRE on call': ['review_attribution', 'patch_severity', 'plan', 'approve', 'execute', 'verify', 'escalate', 'resume', 'reopen', 'close', 'agent_run', 'set_autonomy', 'kill_switch'],
  'Platform engineer': ['review_attribution', 'patch_severity', 'plan', 'approve', 'execute', 'verify', 'escalate', 'resume', 'reopen', 'agent_run', 'set_autonomy', 'kill_switch', 'load_dataset'],
  'Service owner': ['review_attribution'],
  'Engineering manager': ['patch_severity', 'close', 'reopen', 'kill_switch'],
  'auto-agent': ['plan', 'execute', 'verify', 'escalate'],
}

/** Returns null if the role may do it, otherwise a short tooltip reason. */
export function roleBlock(role: string, perm: string): string | null {
  if ((PERMS[role] ?? []).includes(perm)) return null
  const holders = Object.entries(PERMS)
    .filter(([, ps]) => ps.includes(perm))
    .map(([r]) => r)
  return `Your role (${role}) cannot do this. Switch to: ${holders.join(', ')}`
}
