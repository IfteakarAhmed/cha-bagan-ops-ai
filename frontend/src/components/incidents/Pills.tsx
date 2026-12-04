import type { IncidentStatus, Severity } from '../../types'
import { Badge, type Tone } from '../ui/Badge'

const SEV: Record<Severity, Tone> = { SEV1: 'bad', SEV2: 'warn', SEV3: 'info', SEV4: 'neutral' }

export const SeverityPill = ({ s }: { s: Severity }) => <Badge tone={SEV[s]}>{s}</Badge>

export const StatusPill = ({ s }: { s: IncidentStatus }) => (
  <Badge tone={s === 'RESOLVED' ? 'good' : s === 'ESCALATED' || s === 'NEEDS_REVIEW' ? 'warn' : 'neutral'}>{s}</Badge>
)
