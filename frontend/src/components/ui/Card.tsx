import type { ReactNode } from 'react'

export function Card({ title, aside, children, className = '' }: { title?: ReactNode; aside?: ReactNode; children: ReactNode; className?: string }) {
  return (
    <section
      className={`rounded-xl border border-white/[0.09] bg-slate-900/55 shadow-[0_14px_40px_-18px_rgba(0,0,0,0.9),inset_0_1px_0_0_rgba(255,255,255,0.06)] backdrop-blur-xl transition-colors ${className}`}
    >
      {(title || aside) && (
        <header className="flex flex-wrap items-center justify-between gap-3 border-b border-white/[0.07] px-5 py-3">
          <h2 className="text-xs font-semibold uppercase tracking-[0.12em] text-slate-300">{title}</h2>
          {aside}
        </header>
      )}
      <div className="p-5">{children}</div>
    </section>
  )
}
