import { useCallback, useEffect, useRef, useState } from 'react'

export const POLL_MS = 2000

export interface Polled<T> {
  data: T | null
  error: string | null
  refresh: () => void
}

/** Calls `fn` now and every 2 s. A null key pauses polling. The last good data stays visible on errors. */
export function usePoll<T>(fn: () => Promise<T>, key: string | null, intervalMs = POLL_MS): Polled<T> {
  const [data, setData] = useState<T | null>(null)
  const [error, setError] = useState<string | null>(null)
  const fnRef = useRef(fn)
  useEffect(() => {
    fnRef.current = fn
  })

  const run = useCallback(async (isCancelled: () => boolean) => {
    try {
      const d = await fnRef.current()
      if (!isCancelled()) {
        setData(d)
        setError(null)
      }
    } catch (e) {
      if (!isCancelled()) setError(e instanceof Error ? e.message : String(e))
    }
  }, [])

  const [tick, setTick] = useState(0)
  useEffect(() => {
    if (key === null) return
    let cancelled = false
    const isCancelled = () => cancelled
    void run(isCancelled)
    const id = setInterval(() => void run(isCancelled), intervalMs)
    return () => {
      cancelled = true
      clearInterval(id)
    }
  }, [key, intervalMs, run, tick])

  return { data, error, refresh: () => setTick((t) => t + 1) }
}
