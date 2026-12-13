/**
 * The longest a phone that just connected waits before the computer asks for
 * the lists the bar searches (apps, chats, photos, contacts, calls, texts).
 */
export const LISTS_AFTER_MS = 2500

/**
 * Resolves once every request of the first burst (notifications, battery,
 * Deep, sync) has answered or failed, so those small answers come first and
 * the lists start one round trip later, not after a fixed wait. A phone that
 * answers none of them still gets its lists after [capMs].
 */
export function afterBurst(burst: Promise<unknown>[], capMs = LISTS_AFTER_MS): Promise<void> {
  return new Promise((resolve) => {
    const timer = setTimeout(resolve, capMs)
    void Promise.allSettled(burst).then(() => {
      clearTimeout(timer)
      resolve()
    })
  })
}
