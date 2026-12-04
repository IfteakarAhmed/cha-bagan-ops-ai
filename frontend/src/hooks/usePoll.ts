import { useCallback, useEffect, useRef, useState } from 'react'
import { toErrorInfo, type ErrorInfo } from '../api'

export const POLL_MS = 2000

export interface Polled<T> {
  data: T | null
  error: ErrorInfo | null
  refresh: () => void
}

/**
 * Calls `fn` now and every 2 s. A null key pauses polling.
 * Pauses automatically while the browser tab is hidden and resumes immediately when visible.
 * Last good data stays visible on errors so the UI remains usable when the API is down.
 */
export function usePoll<T>(fn: () => Promise<T>, key: string | null, intervalMs = POLL_MS): Polled<T> {
  const [data, setData] = useState<T | null>(null)
  const [error, setError] = useState<ErrorInfo | null>(null)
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
      if (!isCancelled()) setError(toErrorInfo(e))
    }
  }, [])

  const [tick, setTick] = useState(0)
  useEffect(() => {
    if (key === null) return
    let cancelled = false
    const isCancelled = () => cancelled
    if (!document.hidden) void run(isCancelled)

    const id = setInterval(() => {
      if (!document.hidden) void run(isCancelled)
    }, intervalMs)

    const onVis = () => {
      if (!document.hidden) void run(isCancelled)
    }
    document.addEventListener('visibilitychange', onVis)

    return () => {
      cancelled = true
      clearInterval(id)
      document.removeEventListener('visibilitychange', onVis)
    }
  }, [key, intervalMs, run, tick])

  return { data, error, refresh: () => setTick((t) => t + 1) }
}
