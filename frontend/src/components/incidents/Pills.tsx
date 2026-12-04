import { Badge, type Tone } from '../ui/Badge'

function sevTone(s: string): Tone {
  const u = s.toUpperCase()
  if (u.includes('1')) return 'bad'
  if (u.includes('2')) return 'warn'
  if (u.includes('3')) return 'info'
  return 'neutral'
}

export const SeverityPill = ({ s }: { s: string }) => (
  <Badge tone={sevTone(s)} glow>
    {s}
  </Badge>
)

export const StatusPill = ({ s }: { s: string }) => (
  <Badge tone={s === 'RESOLVED' ? 'good' : s === 'ESCALATED' || s === 'NEEDS_REVIEW' ? 'warn' : 'neutral'}>{s}</Badge>
)
