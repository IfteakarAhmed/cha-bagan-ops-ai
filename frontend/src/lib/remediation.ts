import type { PullRequest } from '../types'

/** 7-character form of a git hash; other strings (ids, null) pass through. */
export const shortHash = (h?: string | null): string => (h ? (/^[0-9a-f]{12,}$/i.test(h) ? h.slice(0, 7) : h) : '-')

/** One-line plain-language hint for a CI check, keyed by the check name the CI script reports. */
const CHECK_HINT: Record<string, string> = {
  schema: 'The config file still has the right shape and required fields.',
  bounds: 'Every number is inside the safe limits set in config/gitops.yaml.',
  secrets: 'The change contains no password, token or key.',
}
export const checkHint = (name: string): string => CHECK_HINT[name] ?? `CI check "${name}"`

export const fmtValue = (v: unknown): string => (v === null || v === undefined ? '(not set)' : typeof v === 'string' ? v : JSON.stringify(v))

/** True when the saga failed and compensated (or CI failed): the change was rolled back. */
export const prFailed = (pr: PullRequest): boolean => !!pr.failure || pr.ci?.passed === false

const STATUS_WORDS: Record<string, string> = {
  BRANCHING: 'being prepared',
  OPEN: 'open, waiting for checks',
  CI_PASSED: 'checks passed, not merged yet',
  MERGED: 'merged into the main config, not yet applied by the controller',
  SYNCED: 'merged and applied by the controller',
  CLOSED: 'closed without being applied',
}
export const statusWords = (s: string): string => STATUS_WORDS[s] ?? s

const FAILURE_WORDS: Record<string, string> = {
  ci_failed: 'The automatic checks failed.',
  merge_conflict: 'The change could not be merged cleanly.',
  sync_timeout: 'The GitOps controller did not apply the change in time.',
  config_conflict: 'The live config differs from the main config, so nothing was touched.',
  revert_conflict: 'The revert could not be applied cleanly.',
}
export const failureWords = (kind: string): string => FAILURE_WORDS[kind] ?? kind.replace(/_/g, ' ')
