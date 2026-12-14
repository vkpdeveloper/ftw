import { app, nativeTheme, powerMonitor } from 'electron'
import { execFile } from 'node:child_process'
import { LOW_POWER_LOOK_EVERY, lowPowerFromPmset, plainAlways } from '../shared/plainglass'

/**
 * Whether Liquid glass should draw plainly on this Mac: Low Power Mode on,
 * or Reduce transparency. Electron says nothing of Low Power Mode, so
 * `pmset -g` is asked at start, when the Mac moves between battery and
 * power, wakes, and at most once a minute when a window comes to the front
 * (the person may have switched it from Control Center meanwhile); never on
 * a timer. Reduce transparency comes from nativeTheme as it changes.
 */
export class PlainGlass {
  private lowPower = false
  private reduced = false
  private lookedAt = 0
  private started = false
  /** Each pmset ask is numbered, and an answer older than one already taken is dropped. */
  private asked = 0
  private answered = 0

  constructor(private readonly onChange: () => void) {}

  get plain(): boolean {
    return plainAlways({ lowPower: this.lowPower, reducedTransparency: this.reduced })
  }

  start() {
    if (this.started || process.platform !== 'darwin') return
    this.started = true
    this.reduced = nativeTheme.prefersReducedTransparency
    nativeTheme.on('updated', () => this.set({ reduced: nativeTheme.prefersReducedTransparency }))
    const look = () => this.look()
    powerMonitor.on('on-battery', look)
    powerMonitor.on('on-ac', look)
    powerMonitor.on('resume', look)
    app.on('browser-window-focus', () => {
      if (Date.now() - this.lookedAt >= LOW_POWER_LOOK_EVERY) this.look()
    })
    this.look()
  }

  private look() {
    this.lookedAt = Date.now()
    const ask = ++this.asked
    execFile('/usr/bin/pmset', ['-g'], { timeout: 3000 }, (error, stdout) => {
      if (error || ask < this.answered) return
      this.answered = ask
      this.set({ lowPower: lowPowerFromPmset(String(stdout)) })
    })
  }

  private set(next: { lowPower?: boolean; reduced?: boolean }) {
    const was = this.plain
    if (next.lowPower !== undefined) this.lowPower = next.lowPower
    if (next.reduced !== undefined) this.reduced = next.reduced
    if (this.plain !== was) this.onChange()
  }
}
