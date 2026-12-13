import { type CSSProperties, type RefObject, useEffect, useId, useRef, useState } from 'react'
import type { Rect, Size } from '../../shared/mirrorframe'
import {
  appIconRoom,
  barBattery,
  barClock,
  barIcons,
  BlankStrip,
  CELL_BARS,
  DARK_LOOK,
  nextLook,
  notifApps,
  phoneApps,
  readStrip,
  readTop,
  SAMPLE_EVERY,
  statusBarLayout,
  topSample,
  untilNextMinute,
  WIFI_FILL,
  wedgePath,
  type BarIcon,
  type BarLook,
  type PhoneBar,
  type StripReading,
} from '../../shared/statusbar'
import { useHasFeature, useImageUrl, useSnapshotPart } from '../lib/calm'
import { uses24Hour } from '../lib/taskLine'
import './mirrorstatus.css'

/** The top of the picture as the bar needs it: whether the strip is blank, and how the bar drawn there should look. */
export interface TopStrip {
  blank: boolean
  look: BarLook
}

/**
 * Whether the top of the picture in [canvas] is a blank strip where the
 * phone's status bar should be, and the colour of the app just under it. While
 * [on], a small copy of the top is read a few times a second, and only when a
 * new frame came in since the last read ([frames] counts them); an unchanged
 * picture counts as the same reading. One small read serves both. While
 * [held] is true, a kept picture shows over a black one, so the strip is not
 * read and the bar stays as it was over the kept picture.
 */
export function useBlankTop(canvas: RefObject<HTMLCanvasElement | null>, frames: RefObject<number>, on: boolean, held?: RefObject<boolean>): TopStrip {
  const [blank, setBlank] = useState(false)
  const [look, setLook] = useState<BarLook>(DARK_LOOK)
  // The look set last. It outlives the effect, so a restart compares new readings with the bar as it is.
  const stored = useRef<BarLook>(DARK_LOOK)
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
      if (!el || !ctx || el.width < 2 || el.height < 2 || held?.current) return
      const count = frames.current ?? 0
      if (count !== seen || !last) {
        seen = count
        const { height, sample, stripRows } = topSample({ width: el.width, height: el.height })
        if (small.width !== sample.width || small.height !== sample.height) {
          small.width = sample.width
          small.height = sample.height
        }
        // Smoothed as it shrinks, so the thin strokes of a clock still show as ink.
        ctx.imageSmoothingEnabled = true
        ctx.imageSmoothingQuality = 'high'
        ctx.drawImage(el, 0, 0, el.width, height, 0, 0, sample.width, sample.height)
        const data = ctx.getImageData(0, 0, sample.width, sample.height).data
        last = readStrip(data, sample.width, stripRows)
        // The colour matters only while a bar is drawn, or about to be.
        if (last.dark) {
          const next = nextLook(stored.current, readTop(data, sample.width, sample.height, stripRows))
          if (next) {
            stored.current = next
            setLook(next)
          }
        }
      }
      setBlank(strip.push(last))
    }, SAMPLE_EVERY)
    return () => clearInterval(timer)
  }, [on])
  return { blank, look }
}

/** The bar's clock, turning with each minute: the phone's time in its format when it says them, else this computer's. */
function useBarClock(phone: PhoneBar | null): string {
  const [now, setNow] = useState(() => new Date())
  useEffect(() => {
    const timer = setTimeout(() => setNow(new Date()), untilNextMinute(now) + 50)
    return () => clearTimeout(timer)
  }, [now])
  return barClock(now, phone, uses24Hour())
}

/** Light and dark ink, as a phone's bar has them: white, or a soft black. */
const INK = { light: '#fff', dark: 'rgb(0 0 0 / 0.8)' } as const

/**
 * A status bar drawn over a blank top of the picture, like the phone's own:
 * in the colour of the app under it, with light or dark ink to match. The
 * clock and the apps with notifications sit left of the camera; the alarm,
 * Bluetooth, VPN, Do not disturb, the ringer, Wi-Fi, the mobile signal and
 * the battery on the right. What the phone sends ([phone]) wins; without
 * it, the computer's clock and `device.status`. Taps go through to the
 * phone. It is not part of the picture, so screenshots and recordings leave
 * it out.
 */
export function MirrorStatusBar({ screen, hole, look, phone }: { screen: Size; hole: Rect | null; look: BarLook; phone: PhoneBar | null }) {
  const time = useBarClock(phone)
  const hasDevice = useHasFeature('device')
  const device = useSnapshotPart((s) => s.phone?.device ?? null)
  const path = useSnapshotPart((s) => s.phone?.path ?? null)
  const hasNotifs = useHasFeature('notifications')
  const notifs = useSnapshotPart((s) => s.phone?.notifications)
  const layout = statusBarLayout(screen, hole, look.share)
  const shown = hasDevice ? device : null
  const icons = barIcons(phone, shown, path)
  const room = appIconRoom(layout, time)
  const small = phone ? phoneApps(phone, room) : null
  const apps = small ?? (hasNotifs && notifs ? notifApps(notifs, room) : { pkgs: [], more: false })
  const battery = barBattery(phone, shown)
  const style = {
    height: layout.height,
    backgroundColor: look.background,
    color: INK[look.ink],
    '--sb-bg': look.background,
    '--sb-mid': `${layout.mid}px`,
    '--sb-font': `${layout.font}px`,
    '--sb-icon': `${layout.icon}px`,
  } as CSSProperties
  return (
    <div className="mf-status" style={style} data-ink={look.ink} data-scrim={look.scrim} aria-hidden draggable={false}>
      <div className="mf-status-side" style={{ left: layout.left.x, width: layout.left.width }}>
        <span className="mf-status-time">{time}</span>
        {small
          ? apps.pkgs.map((pkg) => <SmallIcon key={pkg} png={phone?.icons?.[pkg] ?? ''} />)
          : apps.pkgs.map((pkg) => <AppIcon key={pkg} pkg={pkg} />)}
        {apps.more ? <i className="mf-status-more" /> : null}
      </div>
      <div className="mf-status-side mf-status-right" style={{ left: layout.right.x, width: layout.right.width }}>
        {icons.map((icon) => (
          <SystemIcon key={icon.kind} icon={icon} />
        ))}
        {battery ? <Battery level={battery.level} charging={battery.charging} low={battery.low} /> : null}
      </div>
    </div>
  )
}

/** An app's small notification icon from the phone, in the bar's ink, as a phone tints them. */
function SmallIcon({ png }: { png: string }) {
  if (!png) return null
  const url = `url("data:image/png;base64,${png}")`
  return <i className="mf-status-note" style={{ WebkitMaskImage: url, maskImage: url }} />
}

/** An app's icon, small, for phones that send no small icons of their own. Gone while it can't load. */
function AppIcon({ pkg }: { pkg: string }) {
  const url = useImageUrl('icon', pkg)
  const [failed, setFailed] = useState(false)
  if (!url || failed) return null
  return <img className="mf-status-app" src={url} alt="" draggable={false} onError={() => setFailed(true)} />
}

/** Filled 24 px glyphs for the system icons, drawn as a phone draws them. */
const GLYPH: Record<'alarm' | 'bluetooth' | 'btConnected' | 'vpn' | 'dnd' | 'vibrate' | 'silent' | 'airplane', string> = {
  alarm:
    'M22 5.72l-4.6-3.86-1.29 1.53 4.6 3.86L22 5.72zM7.88 3.39L6.6 1.86 2 5.71l1.29 1.53 4.59-3.85zM12.5 8H11v6l4.75 2.85.75-1.23-4-2.37V8zM12 4c-4.97 0-9 4.03-9 9s4.02 9 9 9c4.97 0 9-4.03 9-9s-4.03-9-9-9zm0 16c-3.87 0-7-3.13-7-7s3.13-7 7-7 7 3.13 7 7-3.13 7-7 7z',
  bluetooth:
    'M17.71 7.71L12 2h-1v7.59L6.41 5 5 6.41 10.59 12 5 17.59 6.41 19 11 14.41V22h1l5.71-5.71-4.3-4.29 4.3-4.29zM13 5.83l1.88 1.88L13 9.59V5.83zm1.88 10.46L13 18.17v-3.76l1.88 1.88z',
  btConnected:
    'M7 12l-2-2-2 2 2 2 2-2zm10.71-4.29L12 2h-1v7.59L6.41 5 5 6.41 10.59 12 5 17.59 6.41 19 11 14.41V22h1l5.71-5.71-4.3-4.29 4.3-4.29zM13 5.83l1.88 1.88L13 9.59V5.83zm1.88 10.46L13 18.17v-3.76l1.88 1.88zM19 10l-2 2 2 2 2-2-2-2z',
  vpn: 'M12.65 10C11.83 7.67 9.61 6 7 6c-3.31 0-6 2.69-6 6s2.69 6 6 6c2.61 0 4.83-1.67 5.65-4H17v4h4v-4h2v-4H12.65zM7 14c-1.1 0-2-.9-2-2s.9-2 2-2 2 .9 2 2-.9 2-2 2z',
  dnd: 'M12 2C6.48 2 2 6.48 2 12s4.48 10 10 10 10-4.48 10-10S17.52 2 12 2zm5 11H7v-2h10v2z',
  vibrate:
    'M0 15h2V9H0v6zm3 2h2V7H3v10zm19-8v6h2V9h-2zm-3 8h2V7h-2v10zM16.5 3h-9C6.67 3 6 3.67 6 4.5v15c0 .83.67 1.5 1.5 1.5h9c.83 0 1.5-.67 1.5-1.5v-15c0-.83-.67-1.5-1.5-1.5zM16 19H8V5h8v14z',
  silent:
    'M20 18.69L7.84 6.14 5.27 3.49 4 4.76l2.8 2.8v.01c-.52.99-.8 2.16-.8 3.42v5l-2 2v1h13.73l2 2L21 19.72l-1-1.03zM12 22c1.11 0 2-.89 2-2h-4c0 1.11.89 2 2 2zm6-7.32V11c0-3.08-1.64-5.64-4.5-6.32V4c0-.83-.67-1.5-1.5-1.5s-1.5.67-1.5 1.5v.68c-.15.03-.29.08-.42.12-.1.03-.2.07-.3.11h-.01c-.01 0-.01 0-.02.01-.23.09-.46.2-.68.31 0 0-.01 0-.01.01L18 14.68z',
  airplane: 'M21 16v-2l-8-5V3.5c0-.83-.67-1.5-1.5-1.5S10 2.67 10 3.5V9l-8 5v2l8-2.5V19l-2 1.5V22l3.5-1 3.5 1v-1.5L13 19v-5.5l8 2.5z',
}

/** One system icon on the right of the bar. */
function SystemIcon({ icon }: { icon: BarIcon }) {
  if (icon.kind === 'wifi') return <WifiIcon level={icon.level} />
  if (icon.kind === 'cell') return <CellIcon level={icon.level} label={icon.label} noSim={icon.noSim} />
  const glyph = icon.kind === 'bluetooth' ? (icon.connected ? GLYPH.btConnected : GLYPH.bluetooth) : GLYPH[icon.kind]
  return (
    <svg viewBox="0 0 24 24" className="mf-status-glyph" aria-hidden>
      <path d={glyph} fill="currentColor" />
    </svg>
  )
}

/** The Wi-Fi fan, filled from its point up to the [level], the rest faint. */
function WifiIcon({ level }: { level: number }) {
  const fill = WIFI_FILL[Math.min(4, Math.max(0, level))]
  return (
    <svg viewBox="0 0 24 24" className="mf-status-glyph" aria-hidden>
      <path d={wedgePath(12, 20.5, 16.5)} fill="currentColor" fillOpacity="0.3" strokeLinejoin="round" stroke="currentColor" strokeOpacity="0.3" strokeWidth="1.2" />
      {fill > 0 ? <path d={wedgePath(12, 20.5, 16.5 * fill)} fill="currentColor" strokeLinejoin="round" stroke="currentColor" strokeWidth="1.2" /> : null}
    </svg>
  )
}

/** The mobile signal: four bars, filled up to the [level], with the network's name before it while mobile data is in use. */
function CellIcon({ level, label, noSim }: { level: number; label?: string; noSim: boolean }) {
  return (
    <span className="mf-status-cell-wrap">
      {label ? <span className="mf-status-net">{label}</span> : null}
      <svg viewBox="0 0 20 20" className="mf-status-glyph" aria-hidden>
        {CELL_BARS.map((h, i) => (
          <rect
            key={h}
            x={1 + i * 4.7}
            y={19 - 17 * h}
            width="3.4"
            height={17 * h}
            rx="1"
            fill="currentColor"
            fillOpacity={!noSim && i < level ? 1 : 0.3}
          />
        ))}
        {noSim ? <path d="M12.5 3.5l6 6m0-6l-6 6" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" /> : null}
      </svg>
    </span>
  )
}

/** The bolt shown in the battery while it charges. */
const BOLT = 'M12.4 1.6 7.6 6.6h3.2l-1.2 3.8 4.8-5h-3.2z'

/** The battery: the percent, then the cell filled to the level, with a bolt cut out of it while charging. */
function Battery({ level, charging, low }: { level: number; charging: boolean; low: boolean }) {
  const fill = (17 * level) / 100
  const clip = `sb-level-${useId().replace(/[^A-Za-z0-9_-]/g, '')}`
  return (
    <span className="mf-status-battery" data-low={low}>
      <span className="mf-status-percent">{level}%</span>
      <svg viewBox="0 0 25 12" className="mf-status-cell">
        <defs>
          <clipPath id={clip}>
            <rect x="2.5" y="2.5" width={Math.max(1, fill)} height="7" />
          </clipPath>
        </defs>
        <rect x="0.75" y="0.75" width="20.5" height="10.5" rx="3" fill="none" stroke="currentColor" strokeOpacity="0.5" strokeWidth="1.5" />
        <rect x="22.25" y="4" width="1.75" height="4" rx="0.8" fill="currentColor" fillOpacity="0.5" />
        {fill > 0 ? <rect x="2.5" y="2.5" width={Math.max(1, fill)} height="7" rx="1.6" fill="currentColor" className="mf-status-level" /> : null}
        {charging ? <path d={BOLT} fill="currentColor" /> : null}
        {charging && fill > 0 ? <path d={BOLT} className="mf-status-bolt" clipPath={`url(#${clip})`} /> : null}
      </svg>
    </span>
  )
}
