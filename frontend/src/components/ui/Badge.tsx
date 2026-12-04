import type { ReactNode } from 'react'

export type Tone = 'neutral' | 'good' | 'warn' | 'bad' | 'info'

const TONES: Record<Tone, string> = {
  neutral: 'border-slate-600/70 bg-slate-800/75 text-slate-200',
  good: 'border-emerald-500/40 bg-emerald-950/75 text-emerald-200',
  warn: 'border-amber-500/45 bg-amber-950/75 text-amber-200',
  bad: 'border-rose-500/50 bg-rose-950/80 text-rose-200',
  info: 'border-sky-500/45 bg-sky-950/75 text-sky-200',
}

const GLOWS: Record<Tone, string> = {
  neutral: 'shadow-[0_0_12px_-3px_rgba(148,163,184,0.35)]',
  good: 'shadow-[0_0_14px_-2px_rgba(52,211,153,0.45)]',
  warn: 'shadow-[0_0_16px_-2px_rgba(251,191,36,0.5)]',
  bad: 'shadow-[0_0_18px_-2px_rgba(251,113,133,0.65)]',
  info: 'shadow-[0_0_14px_-2px_rgba(56,189,248,0.5)]',
}

export function Badge({ tone = 'neutral', glow = false, title, children }: { tone?: Tone; glow?: boolean; title?: string; children: ReactNode }) {
  return (
    <span
      title={title}
      className={`inline-flex items-center rounded-md border px-2.5 py-0.5 text-xs font-medium tracking-wide backdrop-blur-sm transition-shadow ${TONES[tone]} ${glow ? GLOWS[tone] : ''}`}
    >
      {children}
    </span>
  )
}
