import { createContext, useCallback, useContext, useState, type ReactNode } from 'react'

type Kind = 'success' | 'error'
interface Toast {
  id: number
  kind: Kind
  text: string
}
const Ctx = createContext<(kind: Kind, text: string) => void>(() => {})

/** Tiny toast stack, bottom right. Click to dismiss; auto-dismiss after 4 s (7 s for errors). */
export function ToastProvider({ children }: { children: ReactNode }) {
  const [items, setItems] = useState<Toast[]>([])
  const dismiss = (id: number) => setItems((l) => l.filter((t) => t.id !== id))
  const push = useCallback((kind: Kind, text: string) => {
    const id = Date.now() + Math.random()
    setItems((l) => [...l.slice(-3), { id, kind, text }])
    setTimeout(() => setItems((l) => l.filter((t) => t.id !== id)), kind === 'error' ? 7000 : 4000)
  }, [])
  return (
    <Ctx.Provider value={push}>
      {children}
      <div className="pointer-events-none fixed bottom-4 right-4 z-50 flex w-80 flex-col gap-2" aria-live="polite">
        {items.map((t) => (
          <button
            key={t.id}
            type="button"
            onClick={() => dismiss(t.id)}
            className={`pointer-events-auto rounded-lg border px-3.5 py-2.5 text-left text-sm shadow-lg backdrop-blur-md ${
              t.kind === 'success' ? 'border-emerald-400/40 bg-emerald-950/90 text-emerald-100' : 'border-rose-400/40 bg-rose-950/90 text-rose-100'
            }`}
          >
            {t.text}
          </button>
        ))}
      </div>
    </Ctx.Provider>
  )
}

export function useToast() {
  const push = useContext(Ctx)
  return { success: (t: string) => push('success', t), error: (t: string) => push('error', t) }
}
