// When Liquid glass draws plainly: solid fills and no blur behind its
// panels. A blur behind each panel is redrawn whenever anything under it
// moves, which costs a Mac's GPU; nobody needs it in a window they are not
// looking at, while the Mac saves power (Low Power Mode) or when they asked
// macOS to reduce transparency. Pure, so tests can run it.

/** How often, at most, a window coming to the front asks whether Low Power Mode changed, in ms. */
export const LOW_POWER_LOOK_EVERY = 60_000

/**
 * Whether `pmset -g` says Low Power Mode is on: `lowpowermode 1`, or on
 * Macs that also have High Power Mode, `powermode 1`.
 */
export function lowPowerFromPmset(out: string): boolean {
  for (const line of out.split('\n')) {
    const m = /^\s*(lowpowermode|powermode)\s+(\d+)\s*$/.exec(line)
    if (m && m[2] === '1') return true
  }
  return false
}

/** Whether every window draws its glass plainly, whatever its focus. */
export function plainAlways(state: { lowPower: boolean; reducedTransparency: boolean }): boolean {
  return state.lowPower || state.reducedTransparency
}

/** Whether this window draws its glass plainly now: always while [plain], and while it is in the background or out of sight. */
export function plainNow(state: { plain: boolean; focused: boolean; visible: boolean }): boolean {
  return state.plain || !state.focused || !state.visible
}
