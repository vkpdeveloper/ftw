import { Moon02Icon, NotificationOff01Icon, VibrateIcon, Wifi01Icon } from '@hugeicons/core-free-icons'
import { type CSSProperties, type RefObject, useEffect, useState } from 'react'
import type { Rect, Size } from '../../shared/mirrorframe'
import {
  appIconRoom,
  batteryShown,
  BlankStrip,
  notifApps,
  readStrip,
  SAMPLE_EVERY,
  statusBarLayout,
  statusIcons,
  statusTime,
  stripSample,
  untilNextMinute,
  type StatusIcon,
  type StripReading,
} from '../../shared/statusbar'
import { useHasFeature, useImageUrl, useSnapshotPart } from '../lib/calm'
import { uses24Hour } from '../lib/taskLine'
import { Icon } from '../ui/kit'
import './mirrorstatus.css'

const STATUS_ICON: Record<StatusIcon, typeof Wifi01Icon> = {
  dnd: Moon02Icon,
  vibrate: VibrateIcon,
  silent: NotificationOff01Icon,
  wifi: Wifi01Icon,
}

/**
 * Whether the top of the picture in [canvas] is a blank strip where the
 * phone's status bar should be. While [on], a small copy of the strip is read
 * a few times a second, and only when a new frame came in since the last
 * read ([frames] counts them); an unchanged picture counts as the same reading.
 */
export function useBlankTop(canvas: RefObject<HTMLCanvasElement | null>, frames: RefObject<number>, on: boolean): boolean {
  const [blank, setBlank] = useState(false)
  useEffect(() => {
    if (!on) {
      setBlank(false)
      return
    }
    const strip = new BlankStrip()
    const small = document.createElement('canvas')
    const ctx = small.getContext('2d', { willReadFrequently: true })
    let seen = -1
    let last: StripReading | null = null
    const timer = setInterval(() => {
      const el = canvas.current
      if (!el || !ctx || el.width < 2 || el.height < 2) return
      const count = frames.current ?? 0
      if (count !== seen || !last) {
        seen = count
        const { height, sample } = stripSample({ width: el.width, height: el.height })
        if (small.width !== sample.width || small.height !== sample.height) {
          small.width = sample.width
          small.height = sample.height
        }
        // Smoothed as it shrinks, so the thin strokes of a clock still show as ink.
        ctx.imageSmoothingEnabled = true
        ctx.imageSmoothingQuality = 'high'
        ctx.drawImage(el, 0, 0, el.width, height, 0, 0, sample.width, sample.height)
        last = readStrip(ctx.getImageData(0, 0, sample.width, sample.height).data, sample.width, sample.height)
      }
      setBlank(strip.push(last))
    }, SAMPLE_EVERY)
    return () => clearInterval(timer)
  }, [on])
  return blank
}

/** The computer's clock as the bar shows it, turning with each minute. */
function useStatusTime(): string {
  const [now, setNow] = useState(() => new Date())
  useEffect(() => {
    const timer = setTimeout(() => setNow(new Date()), untilNextMinute(now) + 50)
    return () => clearTimeout(timer)
  }, [now])
  return statusTime(now, uses24Hour())
}

/**
 * A status bar drawn over a blank top of the picture, like the phone's own:
 * the clock and the apps with notifications on the left of the camera, Do
 * not disturb, the ringer, Wi-Fi and the battery on the right. Taps go
 * through to the phone. It is not part of the picture, so screenshots and
 * recordings leave it out.
 */
export function MirrorStatusBar({ screen, hole }: { screen: Size; hole: Rect | null }) {
  const time = useStatusTime()
  const hasDevice = useHasFeature('device')
  const device = useSnapshotPart((s) => s.phone?.device ?? null)
  const path = useSnapshotPart((s) => s.phone?.path ?? null)
  const hasNotifs = useHasFeature('notifications')
  const notifs = useSnapshotPart((s) => s.phone?.notifications)
  const layout = statusBarLayout(screen, hole)
  const shown = hasDevice ? device : null
  const icons = statusIcons(shown, path)
  const apps = hasNotifs && notifs ? notifApps(notifs, appIconRoom(layout, time)) : { pkgs: [], more: false }
  const battery = shown ? batteryShown(shown) : null
  const style = {
    height: layout.height,
    '--sb-mid': `${layout.mid}px`,
    '--sb-font': `${layout.font}px`,
    '--sb-icon': `${layout.icon}px`,
  } as CSSProperties
  return (
    <div className="mf-status" style={style} aria-hidden>
      <div className="mf-status-side" style={{ left: layout.left.x, width: layout.left.width }}>
        <span className="mf-status-time">{time}</span>
        {apps.pkgs.map((pkg) => (
          <AppIcon key={pkg} pkg={pkg} />
        ))}
        {apps.more ? <i className="mf-status-more" /> : null}
      </div>
      <div className="mf-status-side mf-status-right" style={{ left: layout.right.x, width: layout.right.width }}>
        {icons.map((icon) => (
          <span key={icon} className="mf-status-icon">
            <Icon icon={STATUS_ICON[icon]} size={layout.icon} strokeWidth={2} />
          </span>
        ))}
        {battery ? <Battery level={battery.level} charging={battery.charging} low={battery.low} /> : null}
      </div>
    </div>
  )
}

/** An app's icon, small, as the bar shows the apps that have notifications. Gone while it can't load. */
function AppIcon({ pkg }: { pkg: string }) {
  const url = useImageUrl('icon', pkg)
  const [failed, setFailed] = useState(false)
  if (!url || failed) return null
  return <img className="mf-status-app" src={url} alt="" draggable={false} onError={() => setFailed(true)} />
}

/** The battery: the percent, then the cell filled to the level, with a bolt while charging. */
function Battery({ level, charging, low }: { level: number; charging: boolean; low: boolean }) {
  const fill = (17 * level) / 100
  return (
    <span className="mf-status-battery" data-low={low}>
      <span className="mf-status-percent">{level}%</span>
      <svg viewBox="0 0 25 12" className="mf-status-cell">
        <rect x="0.75" y="0.75" width="20.5" height="10.5" rx="3" fill="none" stroke="currentColor" strokeOpacity="0.55" strokeWidth="1.5" />
        <rect x="22.25" y="4" width="1.75" height="4" rx="0.8" fill="currentColor" fillOpacity="0.55" />
        {fill > 0 ? <rect x="2.5" y="2.5" width={Math.max(1, fill)} height="7" rx="1.6" fill="currentColor" /> : null}
        {charging ? <path d="M12.4 1.6 7.6 6.6h3.2l-1.2 3.8 4.8-5h-3.2z" fill="#fff" stroke="#000" strokeOpacity="0.75" strokeWidth="1" paintOrder="stroke" strokeLinejoin="round" /> : null}
      </svg>
    </span>
  )
}
