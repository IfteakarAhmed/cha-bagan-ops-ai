import { useEffect, useState } from 'react'

type Health =
  | { state: 'loading' }
  | { state: 'ready'; profile: string; database: string }
  | { state: 'down'; message: string }

const POLL_MS = 2000

export default function App() {
  const [health, setHealth] = useState<Health>({ state: 'loading' })

  useEffect(() => {
    let cancelled = false
    async function check() {
      try {
        const res = await fetch('/readyz')
        const body = await res.json().catch(() => ({}))
        if (cancelled) return
        if (res.ok) {
          setHealth({ state: 'ready', profile: body.profile ?? '?', database: body.checks?.database ?? '?' })
        } else {
          setHealth({ state: 'down', message: body.message ?? `HTTP ${res.status}` })
        }
      } catch {
        if (!cancelled) setHealth({ state: 'down', message: 'API unreachable' })
      }
    }
    check()
    const id = setInterval(check, POLL_MS)
    return () => {
      cancelled = true
      clearInterval(id)
    }
  }, [])

  const badge =
    health.state === 'ready'
      ? 'bg-emerald-100 text-emerald-800'
      : health.state === 'down'
        ? 'bg-red-100 text-red-800'
        : 'bg-slate-100 text-slate-600'

  return (
    <main className="mx-auto max-w-xl p-8">
      <h1 className="text-2xl font-semibold">CHA-BAGAN OPS AI</h1>
      <p className="mt-1 text-sm text-slate-500">Agentic incident commander · Cosmic Quartet</p>

      <section className="mt-8 rounded-lg border border-slate-200 p-4">
        <h2 className="text-sm font-medium text-slate-500">API status (/readyz)</h2>
        <p className={`mt-2 inline-block rounded px-3 py-1 text-sm font-medium ${badge}`} data-testid="status">
          {health.state === 'loading' && 'CHECKING'}
          {health.state === 'ready' && 'READY'}
          {health.state === 'down' && 'DOWN'}
        </p>
        {health.state === 'ready' && (
          <p className="mt-2 text-sm text-slate-600">
            profile: {health.profile} · database: {health.database}
          </p>
        )}
        {health.state === 'down' && <p className="mt-2 text-sm text-red-700">{health.message}</p>}
      </section>
    </main>
  )
}
