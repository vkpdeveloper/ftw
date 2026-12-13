import { useCallback, useState } from 'react'

/** True while a Try again pressed on [pressedOn] is still waiting: the answer it waits for has not come in yet. */
export const retryWaiting = (pressedOn: object | null, load: object): boolean => pressedOn !== null && pressedOn === load

/**
 * Try again for a request that failed. While the phone is still answering, [waiting] is true, so the button can show that
 * and take no more presses; a second press would ask again, and a late failure could then replace a good answer.
 * It stops waiting once the request's state changes, whatever the phone said.
 */
export function useRetry(load: object, reload: () => void): { waiting: boolean; retry: () => void } {
  const [pressedOn, setPressedOn] = useState<object | null>(null)
  const waiting = retryWaiting(pressedOn, load)
  const retry = useCallback(() => {
    if (waiting) return
    setPressedOn(load)
    reload()
  }, [waiting, load, reload])
  return { waiting, retry }
}
