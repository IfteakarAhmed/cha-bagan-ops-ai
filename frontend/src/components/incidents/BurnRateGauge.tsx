import { useEffect, useState } from 'react'
import { burn } from '../../lib/time'
import type { TierEval } from '../../types'

interface Props {
  burnRate: number
  tiers: TierEval[]
  firing: boolean
  windowLabel?: string
}

const CX = 160
const CY = 132
const R = 92
const ARC_LEN = Math.PI * R

function polar(frac: number, radius: number) {
  const angle = Math.PI * (1 - frac)
  return { x: CX + radius * Math.cos(angle), y: CY - radius * Math.sin(angle) }
}

export function BurnRateGauge({ burnRate, tiers, firing, windowLabel }: Props) {
  const [mounted, setMounted] = useState(false)
  useEffect(() => {
    const id = requestAnimationFrame(() => setMounted(true))
    return () => cancelAnimationFrame(id)
  }, [])

  const sorted = [...tiers].sort((a, b) => a.factor - b.factor)
  const maxFactor = sorted.length > 0 ? sorted[sorted.length - 1].factor : 0
  const minFactor = sorted.length > 0 ? sorted[0].factor : 0
  const maxScale = Math.max(burnRate, maxFactor) * 1.15 || 1

  const toFrac = (v: number) => Math.min(1, Math.max(0, Math.log1p(Math.max(0, v)) / Math.log1p(maxScale)))
  const valueFrac = mounted ? toFrac(burnRate) : 0
  const dashOffset = ARC_LEN * (1 - valueFrac)

  const tone =
    firing || (maxFactor > 0 && burnRate >= maxFactor)
      ? { stroke: '#fb7185', glow: 'rgba(251, 113, 133, 0.55)', text: 'text-rose-300' }
      : minFactor > 0 && burnRate >= minFactor
        ? { stroke: '#fbbf24', glow: 'rgba(251, 191, 36, 0.5)', text: 'text-amber-300' }
        : { stroke: '#34d399', glow: 'rgba(52, 211, 153, 0.45)', text: 'text-emerald-300' }

  const needle = polar(valueFrac, R)

  return (
    <div className="flex flex-col items-center justify-center rounded-xl border border-white/[0.07] bg-slate-950/55 px-4 py-3">
      <svg viewBox="0 0 320 154" className="w-full max-w-[290px] overflow-visible" role="img" aria-label={`Burn rate gauge ${burn(burnRate)}`}>
        <defs>
          <filter id="gauge-glow" x="-30%" y="-30%" width="160%" height="160%">
            <feDropShadow dx="0" dy="0" stdDeviation="4" floodColor={tone.glow} />
          </filter>
        </defs>

        {/* Track */}
        <path
          d={`M ${CX - R} ${CY} A ${R} ${R} 0 0 1 ${CX + R} ${CY}`}
          fill="none"
          stroke="rgba(148, 163, 184, 0.16)"
          strokeWidth="12"
          strokeLinecap="round"
        />

        {/* Active arc */}
        <path
          d={`M ${CX - R} ${CY} A ${R} ${R} 0 0 1 ${CX + R} ${CY}`}
          fill="none"
          stroke={tone.stroke}
          strokeWidth="12"
          strokeLinecap="round"
          strokeDasharray={ARC_LEN}
          strokeDashoffset={dashOffset}
          filter="url(#gauge-glow)"
          style={{ transition: 'stroke-dashoffset 700ms cubic-bezier(0.16, 1, 0.3, 1), stroke 300ms ease' }}
        />

        {/* Ladder tier threshold ticks from API */}
        {sorted.map((t) => {
          const f = toFrac(t.factor)
          const inner = polar(f, R - 10)
          const outer = polar(f, R + 8)
          const label = polar(f, R + 16)
          const anchor = f < 0.38 ? 'end' : f > 0.62 ? 'start' : 'middle'
          return (
            <g key={t.tier}>
              <line x1={inner.x} y1={inner.y} x2={outer.x} y2={outer.y} stroke="rgba(226, 232, 240, 0.55)" strokeWidth="1.5" />
              <text x={label.x} y={label.y} textAnchor={anchor} dominantBaseline="middle" className="fill-slate-300 font-mono text-[9.5px]">
                T{t.tier} {burn(t.factor)}
              </text>
            </g>
          )
        })}

        {/* Tip dot */}
        <circle
          cx={needle.x}
          cy={needle.y}
          r="5"
          fill="#f8fafc"
          stroke={tone.stroke}
          strokeWidth="2.5"
          style={{ transition: 'cx 700ms cubic-bezier(0.16, 1, 0.3, 1), cy 700ms cubic-bezier(0.16, 1, 0.3, 1)' }}
        />

        {/* Center readout */}
        <text x={CX} y={CY - 22} textAnchor="middle" className={`fill-current font-mono text-3xl font-bold ${tone.text}`}>
          {burn(burnRate)}
        </text>
        <text x={CX} y={CY - 2} textAnchor="middle" className="fill-slate-400 text-[10px] uppercase tracking-[0.14em]">
          {windowLabel ? `burn · ${windowLabel}` : 'burn rate'}
        </text>
      </svg>
    </div>
  )
}
