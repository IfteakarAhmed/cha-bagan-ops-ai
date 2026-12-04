import type { ReactNode } from 'react'

export type Tone = 'neutral' | 'good' | 'warn' | 'bad' | 'info'

const TONES: Record<Tone, string> = {
  neutral: 'border-slate-700 bg-slate-800 text-slate-300',
  good: 'border-emerald-800 bg-emerald-950 text-emerald-300',
  warn: 'border-amber-800 bg-amber-950 text-amber-300',
  bad: 'border-red-800 bg-red-950 text-red-300',
  info: 'border-sky-800 bg-sky-950 text-sky-300',
}

export function Badge({ tone = 'neutral', title, children }: { tone?: Tone; title?: string; children: ReactNode }) {
  return (
    <span title={title} className={`inline-flex items-center rounded border px-2 py-0.5 text-xs font-medium ${TONES[tone]}`}>
      {children}
    </span>
  )
}
