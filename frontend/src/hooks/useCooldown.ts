import { useCallback, useEffect, useRef, useState } from 'react'

/** `cooling` is true for `ms` after `start()`, e.g. to stop double clicks on Verify creating duplicate events. */
export function useCooldown(ms = 3000) {
  const [cooling, setCooling] = useState(false)
  const t = useRef<ReturnType<typeof setTimeout> | null>(null)
  useEffect(
    () => () => {
      if (t.current) clearTimeout(t.current)
    },
    [],
  )
  const start = useCallback(() => {
    setCooling(true)
    if (t.current) clearTimeout(t.current)
    t.current = setTimeout(() => setCooling(false), ms)
  }, [ms])
  return { cooling, start }
}
