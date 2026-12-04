import type { ReactNode } from 'react'

export function Drawer({ title, onClose, children }: { title: string; onClose: () => void; children: ReactNode }) {
  return (
    <div className="animate-fade-in fixed inset-0 z-50 flex justify-end bg-slate-950/70 backdrop-blur-sm" onClick={onClose}>
      <aside
        className="animate-slide-in-right flex h-full w-full max-w-xl flex-col border-l border-white/10 bg-slate-950/90 shadow-[-24px_0_60px_-15px_rgba(0,0,0,0.9)] backdrop-blur-2xl"
        onClick={(e) => e.stopPropagation()}
      >
        <header className="flex items-center justify-between border-b border-white/[0.08] px-5 py-4">
          <h3 className="font-mono text-sm font-medium text-slate-100">{title}</h3>
          <button
            onClick={onClose}
            className="rounded-md border border-white/10 bg-white/[0.04] px-3 py-1 text-xs font-medium text-slate-200 transition-colors hover:bg-white/10"
          >
            Close
          </button>
        </header>
        <div className="flex-1 overflow-auto p-5">{children}</div>
      </aside>
    </div>
  )
}
