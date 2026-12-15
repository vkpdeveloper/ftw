import {
  ArrowRight01Icon,
  ArrowUp02Icon,
  Call02Icon,
  CheckmarkCircle02Icon,
  CloudServerIcon,
  Copy01Icon,
  File01Icon,
  GlobalIcon,
  Key01Icon,
  LocateIcon,
  Message01Icon,
  Moon02Icon,
  NextIcon,
  Notification03Icon,
  NotificationOff03Icon,
  PauseIcon,
  PlayIcon,
  PreviousIcon,
  RecordIcon,
  SmartPhone01Icon,
  SquareArrowUp02Icon,
  StopIcon,
  TouchInteraction01Icon,
  UsbIcon,
  UserIcon,
  VibrateIcon,
  ViewIcon,
  VolumeHighIcon,
  VolumeLowIcon,
  VolumeOffIcon,
  Wifi01Icon,
  Alert02Icon,
  InboxIcon,
  BatteryFullIcon,
  BatteryCharging01Icon,
  BatteryLowIcon,
} from '@hugeicons/core-free-icons'
import type { IconSvgElement } from '@hugeicons/react'
import { AnimatePresence, motion } from 'motion/react'
import { createContext, useCallback, useContext, useEffect, useLayoutEffect, useMemo, useRef, useState, type ReactNode } from 'react'
import type { PathKind, Transfer } from '../../shared/bridge'
import { arrivedSince, awayKeepsLine, awayTick, batteryLine, batteryLow, CODE_FRESH_MS, deepDoneLine, deepSpanMs, homeLayout, needsRows, newNotifsLine, notifGroups, notifPreview, phoneStatusLine, SLOWER_ROUTE_TIP, TEXT_APPS, welcomeLine, WIFI, type HomeDensity, type NotifGroup } from '../../shared/home'
import { delayWords, elapsedWords, sharingFor } from '../../shared/mirrorsummary'
import type { Feature, MediaAction, Notif, Ringer } from '../../shared/protocol'
import { calm, request, useHasFeature, useNow, useSnapshotPart } from '../lib/calm'
import { useSaveLabel } from '../lib/savefolder'
import { useUnshared } from '../lib/buildshares'
import { usePhoneFail } from '../lib/fail'
import { replySend } from '../ui/Held'
import { bytesLabel, sendingLine, sinceLabel } from '../lib/format'
import { useNavigate } from '../lib/nav'
import { shortcutText } from '../lib/shortcut'
import { CameraTiles, type CameraTileProps } from './CameraTiles'
import { FirstRun } from './Pairing'
import { Tooltip, TooltipContent, TooltipTrigger } from '../ui/Tooltip'
import { Icon, PhoneImage, Pill, PillField, RoundButton, Segmented, SolidButton, softSpring, Switch, useToast } from '../ui/kit'

/*
 * Home answers four questions: is my phone OK (the phone card), what needs
 * me (Needs you), what is going on (Now), and what do I want to do (Focus,
 * Send and do). It fits the window and never scrolls (Fitted). Texts stay on
 * the Messages page. Every control says what it does.
 */

const clockOf = (time: number) => new Date(time).toLocaleTimeString([], { hour: 'numeric', minute: '2-digit' })

/** A feature the phone offers, connected or not: away, the cards keep their shape, dimmed. */
function useOffers(feature: Feature): boolean {
  return useSnapshotPart((s) => !!s.phone?.features.includes(feature))
}

/** Whether there is any phone to show; with none paired, Home is the first run: pairing, full page. */
export function Home() {
  const hasPhone = useSnapshotPart((s) => !!s.phone)
  if (!hasPhone) return <FirstRun />
  return <Fitted />
}

/** Home's side padding on each side, as px-6 and short:px-5 set it. */
const SIDE = { roomy: 24, short: 20, tiny: 16 } as const

/**
 * Home fits its window: it never scrolls as a page. It measures itself and
 * picks columns by width and how tightly to pack by height (homeLayout).
 * The bottom padding keeps the cards clear of the dock. Only on a window too
 * small for everything does a column scroll on its own, under the phone card.
 */
function Fitted() {
  const connected = useSnapshotPart((s) => !!s.phone?.connected)
  const box = useRef<HTMLDivElement>(null)
  // What people type on Home, kept here: a new column count or density moves or hides cards, which loses their own state.
  const [kept] = useState(() => new Map<string, unknown>())
  const [size, setSize] = useState(() => ({ width: window.innerWidth, height: window.innerHeight - 52 }))
  useLayoutEffect(() => {
    const el = box.current
    if (!el) return
    const measure = () => setSize((was) => (was.width === el.clientWidth && was.height === el.clientHeight ? was : { width: el.clientWidth, height: el.clientHeight }))
    measure()
    const observer = new ResizeObserver(measure)
    observer.observe(el)
    return () => observer.disconnect()
  }, [])
  const roughDensity = homeLayout(0, size.height).density
  const layout = homeLayout(size.width - 2 * SIDE[roughDensity], size.height)
  const { columns, density } = layout
  const gap = density === 'roomy' ? 'gap-5' : 'gap-3.5'
  const pad = density === 'roomy' ? 'px-6 pt-2' : density === 'short' ? 'px-5 pt-1' : 'px-4 pt-0.5'
  const column = `flex min-w-0 flex-col ${gap} ${columns === 1 ? '' : 'scroll min-h-0 overflow-x-hidden'}`

  const needs = connected ? (
    <>
      <WelcomeBack />
      <DeepDoneLine />
      <DeepRunning />
      <NeedsYou />
      <Now />
    </>
  ) : (
    <>
      <Routes />
      <StillHere />
    </>
  )
  const focus = (
    <>
      {connected ? null : <Away />}
      <Focus />
    </>
  )
  const send = <SendAndDo />

  return (
    <KeptContext.Provider value={kept}>
      <DensityContext.Provider value={density}>
        <div ref={box} className={`h-full overflow-hidden pb-[76px] ${pad}`}>
          <div className={`mx-auto flex h-full max-w-[1480px] flex-col ${gap}`}>
            <PhoneCard />
            {columns === 3 ? (
              <div className={`grid min-h-0 flex-1 grid-cols-[minmax(0,1.3fr)_minmax(0,1fr)_minmax(0,1fr)] ${gap}`}>
                <div className={column}>{needs}</div>
                <div className={column}>{focus}</div>
                <div className={column}>{send}</div>
              </div>
            ) : columns === 2 ? (
              <div className={`grid min-h-0 flex-1 grid-cols-[minmax(0,1.15fr)_minmax(0,1fr)] ${gap}`}>
                <div className={column}>
                  {needs}
                  {send}
                </div>
                <div className={column}>{focus}</div>
              </div>
            ) : (
              // Too narrow for two columns: one stack under the phone card, scrolling on its own if it must.
              <div className={`scroll min-h-0 flex-1 overflow-x-hidden [&>*]:shrink-0 ${column}`}>
                {needs}
                {focus}
                {send}
              </div>
            )}
          </div>
        </div>
      </DensityContext.Provider>
    </KeptContext.Provider>
  )
}

/** How tightly Home packs its cards, for the pieces below. */
const DensityContext = createContext<HomeDensity>('roomy')
const useDensity = () => useContext(DensityContext)

const KeptContext = createContext<Map<string, unknown> | null>(null)

/** State that outlives its card while Home shows: a draft stays when the window's size moves or hides the card. */
function useKept<T>(key: string, initial: T): [T, (next: T) => void] {
  const kept = useContext(KeptContext)
  const [value, setValue] = useState<T>(() => (kept?.has(key) ? (kept.get(key) as T) : initial))
  const set = useCallback(
    (next: T) => {
      kept?.set(key, next)
      setValue(next)
    },
    [kept, key],
  )
  return [value, set]
}

// ---- pieces ----------------------------------------------------------------

/** The flat card every Home section sits on; in Liquid glass, a rim like the other cards. */
const CARD = 'rounded-[22px] bg-ink/[0.07] liquid:bg-surface liquid:glass-rim'
/** A control's surface: a quiet fill, glass in Liquid glass. */
const CONTROL = 'bg-surface hover:bg-surface-strong liquid:glass liquid:hover:bg-surface-strong'

/**
 * A titled part of Home. [shrinks]: it gives up height first when its column
 * runs out (its card scrolls inside), and never below [shrinks] px.
 */
function Section({ label, children, dim = false, shrinks }: { label: ReactNode; children: ReactNode; dim?: boolean; shrinks?: number }) {
  const density = useDensity()
  return (
    <motion.section
      layout="position"
      transition={softSpring}
      className={`flex flex-col ${shrinks ? 'min-h-0' : 'shrink-0'} ${dim ? 'pointer-events-none opacity-40' : ''}`}
      style={shrinks ? { minHeight: shrinks } : undefined}
      inert={dim || undefined}
    >
      <h2 className={`shrink-0 px-1.5 text-[13px] font-semibold text-muted ${density === 'roomy' ? 'pb-2.5' : 'pb-1.5'}`}>{label}</h2>
      {children}
    </motion.section>
  )
}

/** A big pill for the phone card: solid for the main action, else a quiet glass one. */
function CardButton({ icon, children, onClick, solid = false, disabled }: { icon?: IconSvgElement; children: ReactNode; onClick: () => void; solid?: boolean; disabled?: boolean }) {
  const roomy = useDensity() === 'roomy'
  return (
    <button
      onClick={onClick}
      disabled={disabled}
      className={`inline-flex ${roomy ? 'h-11' : 'h-10'} shrink-0 items-center gap-2 rounded-full px-[18px] text-[14px] font-medium transition-[background-color,opacity] disabled:opacity-40 ${solid ? 'bg-ink text-bg hover:opacity-90' : CONTROL}`}
    >
      {icon ? <Icon icon={icon} size={17} /> : null}
      {children}
    </button>
  )
}

type Tone = 'plain' | 'warn' | 'faint'
const TONE: Record<Tone, string> = {
  plain: 'bg-ink/[0.08] text-ink/80 liquid:bg-surface liquid:glass-rim',
  // Amber only for a low battery, readable on black and on white.
  warn: 'bg-[rgb(245_165_36/0.18)] text-[color-mix(in_srgb,#f5a524_62%,var(--ink))] liquid:glass-rim',
  faint: 'bg-ink/[0.06] text-ink/55 liquid:bg-surface liquid:glass-rim',
}

function Chip({ icon, children, tone = 'plain' }: { icon?: IconSvgElement; children: ReactNode; tone?: Tone }) {
  const roomy = useDensity() === 'roomy'
  return (
    <span className={`inline-flex ${roomy ? 'h-8' : 'h-7'} shrink-0 items-center gap-1.5 whitespace-nowrap rounded-full px-3 text-[13px] ${TONE[tone]}`}>
      {icon ? <Icon icon={icon} size={15} /> : null}
      {children}
    </span>
  )
}

/** A pressed-or-not pill for the phone screen's state; red only for a recording. */
function StateToggle({ icon, children, on, onClick, red = false, disabled }: { icon: IconSvgElement; children: ReactNode; on: boolean; onClick: () => void; red?: boolean; disabled?: boolean }) {
  const roomy = useDensity() === 'roomy'
  const look = on
    ? red
      ? 'bg-[rgb(255_90_80/0.2)] text-[color-mix(in_srgb,#ff5a50_60%,var(--ink))] liquid:glass-rim'
      : 'bg-ink text-bg'
    : CONTROL
  return (
    <button
      aria-pressed={on}
      onClick={onClick}
      disabled={disabled}
      className={`inline-flex ${roomy ? 'h-[38px]' : 'h-8'} shrink-0 items-center gap-2 rounded-full px-4 text-[13.5px] font-medium transition-colors disabled:opacity-40 ${look}`}
    >
      <Icon icon={icon} size={16} />
      {children}
    </button>
  )
}

/** A round badge for a row: an icon on a soft disc. */
function Badge({ icon }: { icon: IconSvgElement }) {
  const roomy = useDensity() === 'roomy'
  return (
    <span aria-hidden className={`grid shrink-0 place-items-center rounded-full bg-ink/[0.09] liquid:bg-surface liquid:glass-rim ${roomy ? 'h-10 w-10' : 'h-8 w-8'}`}>
      <Icon icon={icon} size={roomy ? 19 : 17} />
    </span>
  )
}

/** A Needs you or Now row's padding: slimmer on a short window. */
function useRowPad() {
  return useDensity() === 'roomy' ? 'px-[18px] py-3.5' : 'px-4 py-2.5'
}

/** One Needs you row: a badge, what it is, and its actions. */
function NeedRow({ icon, title, sub, actions, top = false }: { icon: IconSvgElement; title: ReactNode; sub?: ReactNode; actions?: ReactNode; top?: boolean }) {
  const pad = useRowPad()
  return (
    <div className={`flex items-center gap-3.5 ${pad} ${top ? 'items-start' : ''}`}>
      <Badge icon={icon} />
      <div className="min-w-0 flex-1">
        <div className="truncate text-[15px]">{title}</div>
        {sub ? <div className="mt-0.5 truncate text-[13px] text-ink/55">{sub}</div> : null}
      </div>
      {actions ? <div className="flex shrink-0 items-center gap-2">{actions}</div> : null}
    </div>
  )
}

/** Shows what failed in a toast, in plain words with the fix; the phone's own words under Details. */
const useFail = usePhoneFail

// ---- phone card --------------------------------------------------------------

const RINGERS: { value: Ringer; label: string; icon: IconSvgElement }[] = [
  { value: 'normal', label: 'Ring', icon: Notification03Icon },
  { value: 'vibrate', label: 'Vibrate', icon: VibrateIcon },
  { value: 'silent', label: 'Silent', icon: NotificationOff03Icon },
]
const ringerOf = (mode: Ringer) => RINGERS.find((r) => r.value === mode) ?? RINGERS[0]

/** The phone card: is my phone OK, at a look, with the two things people do most. */
function PhoneCard() {
  const name = useSnapshotPart((s) => s.phone?.name ?? '')
  const connected = useSnapshotPart((s) => !!s.phone?.connected)
  const path = useSnapshotPart((s) => s.phone?.path ?? null)
  const relayed = useSnapshotPart((s) => !!s.phone?.relayed)
  const device = useSnapshotPart((s) => s.phone?.device ?? null)
  const profile = useSnapshotPart((s) => s.phone?.profile ?? null)
  const deepUntil = useSnapshotPart((s) => (s.phone?.deep?.active ? (s.phone.deep.endsAt ?? null) : null))
  const summary = useSnapshotPart((s) => s.phones.find((p) => p.id === s.phone?.id) ?? null)
  const mirror = useSnapshotPart((s) => s.mirror)
  const phoneId = useSnapshotPart((s) => s.phone?.id ?? null)
  const hasDevice = useHasFeature('device')
  const hasProfiles = useHasFeature('profiles')
  const density = useDensity()
  const needs = useNeeds().rows
  // Away, the countdown to the next try ticks each second; connected, or away and trying now, a minute is enough.
  const now = useNow(awayTick(!connected, summary?.nextTry, Date.now(), 60_000))
  // Only the phone the screen window shows has its share on this card.
  const sharing = connected && sharingFor(mirror, phoneId)
  // Kept here, not in the buttons: the phone rings on while its screen is shared, so Stop ringing stays.
  const [ringing, setRinging] = useState(false)
  // Away or another phone, as before when the buttons went away: the ring is not known to go on.
  useEffect(() => setRinging(false), [connected, phoneId])

  const status = phoneStatusLine({
    connected,
    path,
    relayed,
    sharing,
    needs,
    deepUntil,
    lastSeen: summary?.lastSeen ?? null,
    nextTry: summary?.nextTry ?? null,
    now,
    clock: clockOf,
  })

  const chips: ReactNode[] = []
  if (!connected) {
    if (device) chips.push(<Chip key="seen" icon={BatteryFullIcon} tone="faint">Last seen at {device.battery}%</Chip>)
  } else {
    if (sharing && mirror.delayMs !== null) chips.push(<Chip key="delay" icon={TouchInteraction01Icon}>{delayWords(mirror.delayMs)}</Chip>)
    if (hasDevice && device) {
      const low = batteryLow(device)
      chips.push(
        <Chip key="battery" icon={device.charging ? BatteryCharging01Icon : low ? BatteryLowIcon : BatteryFullIcon} tone={low ? 'warn' : 'plain'}>
          {batteryLine(device)}
        </Chip>,
      )
      const ringer = ringerOf(device.ringer)
      chips.push(<Chip key="ringer" icon={ringer.icon}>{ringer.label}</Chip>)
      if (!sharing) chips.push(<Chip key="dnd" icon={Moon02Icon}>Do not disturb {device.dnd ? 'on' : 'off'}</Chip>)
    }
    if (hasProfiles && profile) chips.push(<Chip key="profile" icon={UserIcon}>{profile.name}</Chip>)
  }

  return (
    <section
      aria-label="Phone"
      className={`${CARD} flex shrink-0 flex-wrap items-center gap-x-7 ${density === 'roomy' ? 'gap-y-5 px-[26px] py-6' : density === 'short' ? 'gap-y-3 px-[22px] py-4' : 'gap-y-2.5 px-5 py-3'}`}
    >
      <div className={`flex min-w-0 flex-col ${density === 'roomy' ? 'flex-[1_1_440px] gap-3' : density === 'short' ? 'flex-[1_1_380px] gap-2' : 'flex-[1_1_280px] gap-1.5'}`}>
        <div className="flex items-center gap-2 text-[13px] text-ink/70">
          <span className={`h-2 w-2 shrink-0 rounded-full ${connected ? 'bg-ink' : 'bg-ink/30'}`} />
          <span className="truncate" title={connected && relayed && path === 'tailscale' ? SLOWER_ROUTE_TIP : undefined}>
            {density === 'tiny' && connected && hasDevice && device ? `${status} · ${batteryLine(device)}` : status}
          </span>
        </div>
        <h1 className={`display truncate leading-[1.05] ${density === 'roomy' ? 'text-[42px]' : density === 'short' ? 'text-[34px]' : 'text-[28px]'}`}>{name}</h1>
        {/* On a tiny window the chips give way: Focus right below shows the ringer, Do not disturb and profile, the status line the battery. */}
        {chips.length && density !== 'tiny' ? <div className="flex flex-wrap gap-2">{chips}</div> : null}
        {sharing ? <MirrorToggles /> : null}
      </div>
      <div className="flex flex-wrap items-center gap-2.5">
        {connected ? sharing ? <MirrorButtons ringing={ringing} setRinging={setRinging} /> : <PhoneButtons ringing={ringing} setRinging={setRinging} /> : <TryNow />}
      </div>
    </section>
  )
}

function TryNow() {
  return (
    <CardButton solid icon={ArrowRight01Icon} onClick={() => void calm.invoke('tryNow')}>
      Try now
    </CardButton>
  )
}

interface Ringing {
  ringing: boolean
  setRinging: (on: boolean) => void
}

/** Find phone, or Stop ringing while it rings. */
function RingButton({ ringing, setRinging, solid = false }: Ringing & { solid?: boolean }) {
  const fail = useFail()
  return (
    <CardButton
      icon={ringing ? StopIcon : LocateIcon}
      solid={solid}
      onClick={() => {
        const on = !ringing
        setRinging(on)
        void request('find.ring', { on }).catch((e: unknown) => {
          setRinging(false)
          fail(e)
        })
      }}
    >
      {ringing ? 'Stop ringing' : 'Find phone'}
    </CardButton>
  )
}

function PhoneButtons(ring: Ringing) {
  const hasScreen = useHasFeature('screen')
  const hasDevice = useHasFeature('device')
  // The global shortcut, while it works, so it can be learned from the button.
  const chord = useSnapshotPart((s) => (s.shortcuts.showScreen.on ? s.shortcuts.showScreen.accelerator : ''))
  return (
    <>
      {hasScreen ? (
        <CardButton solid icon={SmartPhone01Icon} onClick={() => void calm.invoke('openMirror')}>
          Show phone screen
          {chord ? <span className="font-normal text-bg/55">{shortcutText(chord)}</span> : null}
        </CardButton>
      ) : null}
      {hasDevice ? <RingButton {...ring} solid={!hasScreen} /> : null}
    </>
  )
}

/** While the phone screen window is open: back to it, or stop showing it; Stop ringing stays while the phone rings. */
function MirrorButtons(ring: Ringing) {
  return (
    <>
      <CardButton solid icon={SquareArrowUp02Icon} onClick={() => void calm.invoke('mirrorHome', 'front')}>
        Bring to front
      </CardButton>
      <CardButton icon={StopIcon} onClick={() => void calm.invoke('mirrorHome', 'stop')}>
        Stop
      </CardButton>
      {ring.ringing ? <RingButton {...ring} /> : null}
    </>
  )
}

/** Control, Sound and Recording of the phone screen window, each saying what it is: View only is a plain chip, as there is nothing to press. */
function MirrorToggles() {
  const mirror = useSnapshotPart((s) => s.mirror)
  const soundOffered = useHasFeature('mirror.audio')
  const now = useNow(mirror.recordingSince ? 1000 : 60_000)
  const recording = mirror.recordingSince !== null
  return (
    <div className="flex flex-wrap gap-2">
      {mirror.control ? (
        <StateToggle icon={TouchInteraction01Icon} on onClick={() => void calm.invoke('mirrorHome', 'control')}>
          Stop control
        </StateToggle>
      ) : mirror.live ? (
        <Chip icon={ViewIcon} tone="faint">
          View only
        </Chip>
      ) : null}
      {soundOffered ? (
        // The saved choice, as the window's speaker button shows it; the click flips that choice.
        <StateToggle icon={mirror.soundChoice ? VolumeHighIcon : VolumeOffIcon} on={mirror.soundChoice} onClick={() => void calm.invoke('mirrorHome', 'sound')}>
          {mirror.soundChoice ? 'Audio on' : 'Audio off'}
        </StateToggle>
      ) : null}
      <StateToggle icon={recording ? StopIcon : RecordIcon} on={recording} red disabled={!mirror.live && !recording} onClick={() => void calm.invoke('mirrorHome', 'record')}>
        {recording ? `Recording ${elapsedWords(now - (mirror.recordingSince ?? now))}` : 'Record'}
      </StateToggle>
    </div>
  )
}

// ---- needs you ---------------------------------------------------------------

/** Everything Needs you shows, worked out once for the list and the phone card's count. */
function useNeeds() {
  const call = useSnapshotPart((s) => (s.phone?.call && s.phone.call.state !== 'idle' ? s.phone.call : null))
  const otp = useSnapshotPart((s) => s.phone?.otp ?? null)
  const transfers = useSnapshotPart((s) => s.transfers)
  const notifications = useSnapshotPart((s) => s.phone?.notifications)
  const hasNotifs = useHasFeature('notifications')
  const now = useNow(30_000)
  const code = otp && now - otp.time <= CODE_FRESH_MS ? otp : null
  // Texts stay on the Messages page: most are carriers and banks, and a code from one shows as its own row.
  const groups = hasNotifs ? notifGroups(notifications ?? [], TEXT_APPS) : []
  // A send that stopped, among the latest few.
  const failed = transfers.slice(0, 5).filter((t) => t.direction === 'out' && t.state === 'failed')
  const rows = needsRows({ call: !!call, code: !!code, failedSends: failed.length, notifGroups: groups.length })
  return { call, code, groups, failed, rows }
}

/** Shortest Needs you gets in a full column: its label, the notifications line and about one app. */
const NEEDS_MIN_PX = 150

function NeedsYou() {
  const { call, code, groups, failed, rows } = useNeeds()
  const deep = useSnapshotPart((s) => !!s.phone?.deep?.active)
  const roomy = useDensity() === 'roomy'
  if (!rows) {
    // Nothing to do: one quiet line, so Now and Send and do get the room.
    return (
      <Section label="Needs you">
        <div className={`${CARD} flex items-center gap-3 ${roomy ? 'px-[18px] py-3.5' : 'px-4 py-2.5'}`}>
          <Icon icon={CheckmarkCircle02Icon} size={18} className="shrink-0 text-ink/60" />
          <div className="min-w-0 truncate text-[14px]">
            Nothing needs you
            <span className="text-ink/50">{deep ? ', codes and calls still show up here' : ', new codes, calls and notifications show up here'}</span>
          </div>
        </div>
      </Section>
    )
  }
  return (
    <Section label={`Needs you · ${rows}`} shrinks={NEEDS_MIN_PX}>
      <div className={`${CARD} scroll min-h-0 overflow-x-hidden [&>*+*]:border-t [&>*+*]:border-ink/[0.07]`}>
        <AnimatePresence initial={false}>
          {call ? <Appear key="call"><CallRow /></Appear> : null}
          {code ? <Appear key="code"><CodeRow /></Appear> : null}
          {failed.map((t) => (
            <Appear key={t.id}>
              <FailedRow transfer={t} />
            </Appear>
          ))}
          {groups.length ? <Appear key="notifs"><NotifsRow groups={groups} /></Appear> : null}
        </AnimatePresence>
      </div>
    </Section>
  )
}

function Appear({ children }: { children: ReactNode }) {
  return (
    <motion.div initial={{ opacity: 0, height: 0 }} animate={{ opacity: 1, height: 'auto' }} exit={{ opacity: 0, height: 0 }} transition={softSpring}>
      {children}
    </motion.div>
  )
}

function CallRow() {
  const call = useSnapshotPart((s) => s.phone?.call ?? null)
  const phoneName = useSnapshotPart((s) => s.phone?.name ?? 'the phone')
  const fail = useFail()
  const [busy, setBusy] = useState(false)
  if (!call || call.state === 'idle') return null
  const who = call.name || call.number || 'Someone'
  const act = (t: 'call.answer' | 'call.decline') => {
    setBusy(true)
    void request(t, {})
      .catch(fail)
      .finally(() => setBusy(false))
  }
  const ringing = call.state === 'ringing'
  return (
    <NeedRow
      icon={Call02Icon}
      title={ringing ? `${who} is calling` : `On a call with ${who}`}
      sub={ringing ? `On ${phoneName}, ringing now` : `On ${phoneName}`}
      actions={
        ringing ? (
          <>
            <Pill disabled={busy} onClick={() => act('call.decline')}>Decline</Pill>
            <Pill active disabled={busy} onClick={() => act('call.answer')}>Answer</Pill>
          </>
        ) : (
          <Pill disabled={busy} onClick={() => act('call.decline')}>End call</Pill>
        )
      }
    />
  )
}

/** How long the code's Copy button says Copied. */
const COPIED_MS = 1500

/**
 * The latest code and when it came. It was copied on arrival, but the
 * clipboard clears it later, so the row only offers to copy it again.
 */
function CodeRow() {
  const otp = useSnapshotPart((s) => s.phone?.otp ?? null)
  const phoneId = useSnapshotPart((s) => s.phone?.id ?? '')
  const roomy = useDensity() === 'roomy'
  // Which phone's code was copied, so switching phones or a new code never shows Copied for another one.
  const [copiedKey, setCopiedKey] = useState<string | null>(null)
  const key = otp ? `${phoneId}\n${otp.code}\n${otp.time}` : ''
  const shownKey = useRef(key)
  useEffect(() => {
    shownKey.current = key
  }, [key])
  useEffect(() => {
    if (!copiedKey) return
    const timer = setTimeout(() => setCopiedKey(null), COPIED_MS)
    return () => clearTimeout(timer)
  }, [copiedKey])
  if (!otp) return null
  const copied = copiedKey === key
  return (
    <NeedRow
      icon={Key01Icon}
      title={<span className={`selectable font-mono font-light tracking-[0.16em] ${roomy ? 'text-[26px]' : 'text-[21px]'}`}>{otp.code}</span>}
      sub={`Code from ${otp.appName}, ${clockOf(otp.time)}`}
      actions={
        <Pill
          onClick={() => {
            void navigator.clipboard.writeText(otp.code).then(() => {
              // A late answer for a code no longer shown is ignored.
              if (shownKey.current === key) setCopiedKey(key)
            })
          }}
        >
          <Icon icon={copied ? CheckmarkCircle02Icon : Copy01Icon} size={15} />
          {copied ? 'Copied' : 'Copy'}
        </Pill>
      }
    />
  )
}

/** Apps shown before Open all: enough to see who wrote, short enough to stay calm. Fewer on a tiny window. */
const SHOWN_APPS: Record<HomeDensity, number> = { roomy: 3, short: 3, tiny: 2 }

function FailedRow({ transfer }: { transfer: Transfer }) {
  return (
    <NeedRow
      icon={Alert02Icon}
      title={`${transfer.name} did not send`}
      sub={transfer.reason ? `Stopped, ${transfer.reason}` : 'Stopped, the phone went away'}
      actions={<Pill onClick={() => void calm.invoke('retryTransfer', transfer.id)}>Try again</Pill>}
    />
  )
}

/** New notifications by app: its icon and name, how many, the newest one, and Reply where the app takes one. */
function NotifsRow({ groups }: { groups: NotifGroup[] }) {
  const navigate = useNavigate()
  const pad = useRowPad()
  const density = useDensity()
  const indent = density === 'roomy' ? 'pl-[54px]' : 'pl-[46px]'
  const total = groups.reduce((n, g) => n + g.count, 0)
  const shown = groups.slice(0, SHOWN_APPS[density])
  return (
    <div className={pad}>
      <div className="flex items-center gap-3.5">
        <Badge icon={InboxIcon} />
        <div className="min-w-0 flex-1 text-[15px]">{newNotifsLine(total)}</div>
        <Pill onClick={() => navigate('notifications')}>Open all</Pill>
      </div>
      <ul className={`mt-1 flex flex-col ${indent}`}>
        {shown.map((group) => (
          <NotifGroupRow key={group.pkg} group={group} />
        ))}
      </ul>
      {groups.length > shown.length ? (
        <div className={`${indent} pt-1 text-[12.5px] text-muted`}>
          and {groups.length - shown.length} more {groups.length - shown.length === 1 ? 'app' : 'apps'} on the Notifications page
        </div>
      ) : null}
    </div>
  )
}

function NotifGroupRow({ group }: { group: NotifGroup }) {
  const navigate = useNavigate()
  const toast = useToast()
  const fail = useFail()
  // The notification Reply was opened on, kept while the person writes: a newer one from the same app does not take the draft.
  const [replyingTo, setReplyingTo] = useKept<Notif | null>(`reply:${group.pkg}`, null)
  const [text, setText] = useKept(`replyText:${group.pkg}`, '')
  const [sending, setSending] = useState(false)
  const preview = notifPreview(group.newest)
  const replyTo = group.replyTo
  const send = async () => {
    const target = replyingTo
    if (!target || !text.trim()) return
    setSending(true)
    try {
      const waits = await replySend({ t: 'notif.reply', params: { key: target.key, text: text.trim() } })
      setText('')
      setReplyingTo(null)
      if (!waits) toast('Sent')
    } catch (error) {
      fail(error, 'notif.reply')
    } finally {
      setSending(false)
    }
  }
  return (
    <li className="py-2">
      <div className="flex items-center gap-3">
        <PhoneImage kind="icon" id={group.pkg} className="h-8 w-8 shrink-0 rounded-[9px]" />
        <button onClick={() => navigate('notifications')} className="min-w-0 flex-1 text-left" title={`Open ${group.appName} on the Notifications page`}>
          <div className="flex items-baseline gap-2">
            <span className="truncate text-[13px] text-ink/60">{group.appName}</span>
            {group.count > 1 ? <span className="shrink-0 rounded-full bg-ink/[0.08] px-1.5 text-[11.5px] leading-[18px] text-ink/70 liquid:bg-surface">{group.count}</span> : null}
            <span className="ml-auto shrink-0 text-[12.5px] text-muted">{sinceLabel(group.time)}</span>
          </div>
          <div className="truncate text-[14.5px]">
            {preview.title ? <span className="font-medium">{preview.title}</span> : null}
            {preview.title && preview.text ? <span className="text-ink/60"> · </span> : null}
            {preview.text ? <span className="text-ink/70">{preview.text}</span> : null}
          </div>
        </button>
        {replyTo && !replyingTo ? <Pill onClick={() => setReplyingTo(replyTo)}>Reply</Pill> : null}
      </div>
      <AnimatePresence initial={false}>
        {replyingTo ? (
          <motion.div initial={{ opacity: 0, height: 0 }} animate={{ opacity: 1, height: 'auto' }} exit={{ opacity: 0, height: 0 }} transition={softSpring} className="overflow-hidden">
            <div className="flex items-center gap-2 pl-11 pt-2">
              <div className="min-w-0 flex-1">
                <PillField
                  value={text}
                  onChange={setText}
                  onSubmit={() => void send()}
                  autoFocus
                  disabled={sending}
                  placeholder={`Reply to ${replyingTo.title || group.appName}`}
                  trailing={<RoundButton icon={ArrowUp02Icon} label="Send" size={36} active={!!text.trim()} disabled={sending} onClick={() => void send()} />}
                />
              </div>
              <Pill onClick={() => setReplyingTo(null)}>Cancel</Pill>
            </div>
          </motion.div>
        ) : null}
      </AnimatePresence>
    </li>
  )
}

// ---- now -----------------------------------------------------------------------

/** What is going on: live updates, what plays, files on their way. Hidden when nothing is. */
function Now() {
  const live = useSnapshotPart((s) => s.phone?.liveUpdates)
  const media = useSnapshotPart((s) => s.phone?.media ?? null)
  const all = useSnapshotPart((s) => s.transfers)
  const hasNotifs = useHasFeature('notifications')
  const hasMedia = useHasFeature('media')
  const updates = hasNotifs ? (live ?? []) : []
  // Failed sends sit in Needs you (with Try again); the rest of the latest few, failed receives too, show here.
  const transfers = all.slice(0, 5).filter((t) => !(t.direction === 'out' && t.state === 'failed')).slice(0, 3)
  const playing = hasMedia ? media : null
  const pad = useRowPad()
  if (!updates.length && !playing && !transfers.length) return null
  return (
    <Section label="Now">
      <div className={`${CARD} overflow-hidden [&>*+*]:border-t [&>*+*]:border-ink/[0.07]`}>
        {playing ? <NowPlaying /> : null}
        {updates.map((item) => (
          <div key={item.key} className={`flex items-center gap-3.5 ${pad}`}>
            <PhoneImage kind="icon" id={item.pkg} className="h-8 w-8 shrink-0 rounded-[9px]" />
            <div className="min-w-0 flex-1">
              <div className="truncate text-[14.5px]">{item.title}</div>
              <div className="truncate text-[13px] text-ink/55">{[item.status, item.appName].filter(Boolean).join(' · ')}</div>
            </div>
            {item.percent != null ? <Progress value={item.percent / 100} /> : null}
          </div>
        ))}
        <AnimatePresence initial={false}>
          {transfers.map((t) => (
            <Appear key={t.id}>
              <TransferRow transfer={t} />
            </Appear>
          ))}
        </AnimatePresence>
      </div>
    </Section>
  )
}

function Progress({ value }: { value: number }) {
  return (
    <div className="h-1 w-[90px] shrink-0 overflow-hidden rounded-full bg-ink/[0.12]">
      <motion.div className="h-full rounded-full bg-ink/80" animate={{ width: `${Math.max(0, Math.min(1, value)) * 100}%` }} transition={softSpring} />
    </div>
  )
}

function NowPlaying() {
  const media = useSnapshotPart((s) => s.phone?.media ?? null)
  const phoneName = useSnapshotPart((s) => s.phone?.name ?? '')
  const toast = useToast()
  const pad = useRowPad()
  const density = useDensity()
  const tiny = density === 'tiny'
  const art = density === 'roomy' ? 'h-14 w-14' : tiny ? 'h-10 w-10' : 'h-11 w-11'
  if (!media) return null
  const control = (action: MediaAction) => void request('media.control', { action }).catch(() => toast('The phone did not respond'))
  return (
    <div className={`flex items-center gap-3.5 ${pad}`}>
      {media.art ? (
        // Main swaps the phone's base64 art for a calmimg:// URL (main/mediaart.ts).
        <img src={media.art} className={`${art} shrink-0 rounded-[14px] object-cover`} alt="" />
      ) : (
        <div className={`grid ${art} shrink-0 place-items-center rounded-[14px] bg-surface text-muted`}>♪</div>
      )}
      <div className="min-w-0 flex-1">
        <div className="truncate text-[15px]">{media.title ?? 'Unknown'}</div>
        <div className="truncate text-[13px] text-ink/55">{[media.artist, media.playing ? `Playing on ${phoneName}` : `Paused on ${phoneName}`].filter(Boolean).join(' · ')}</div>
      </div>
      <div className="flex shrink-0 items-center gap-1.5">
        {tiny ? null : <RoundButton icon={VolumeLowIcon} label="Volume down" size={32} onClick={() => control('volume_down')} />}
        <RoundButton icon={PreviousIcon} label="Previous" size={tiny ? 34 : 38} onClick={() => control('prev')} />
        <RoundButton icon={media.playing ? PauseIcon : PlayIcon} label={media.playing ? 'Pause' : 'Play'} active size={tiny ? 38 : 44} onClick={() => control(media.playing ? 'pause' : 'play')} />
        <RoundButton icon={NextIcon} label="Next" size={tiny ? 34 : 38} onClick={() => control('next')} />
        {tiny ? null : <RoundButton icon={VolumeHighIcon} label="Volume up" size={32} onClick={() => control('volume_up')} />}
      </div>
    </div>
  )
}

function TransferRow({ transfer: t }: { transfer: Transfer }) {
  const pad = useRowPad()
  const folder = useSaveLabel()
  return (
    <div className={`flex items-center gap-3.5 ${pad}`}>
      <span aria-hidden className="grid h-8 w-8 shrink-0 place-items-center text-ink/70">
        <Icon icon={File01Icon} size={18} />
      </span>
      <div className="min-w-0 flex-1">
        <div className="truncate text-[14.5px]">{t.name}</div>
        <div className="truncate text-[13px] text-ink/55">
          {t.state === 'running'
            ? `${t.direction === 'in' ? 'Receiving' : 'Sending'}, ${bytesLabel(t.done)} of ${bytesLabel(t.size)}`
            : t.state === 'failed'
              ? `${t.direction === 'in' ? 'Did not arrive' : 'Did not send'}, ${t.reason ?? 'the phone went away'}`
              : `${t.direction === 'in' ? `Saved in ${folder}` : 'Sent'}, ${bytesLabel(t.size)}`}
        </div>
      </div>
      {t.state === 'running' ? (
        <Progress value={t.size ? t.done / t.size : 0} />
      ) : t.state === 'done' && t.direction === 'in' && t.path ? (
        <Pill onClick={() => void calm.invoke('openDownload', t.path!)}>Show in folder</Pill>
      ) : null}
    </div>
  )
}

// ---- deep mode -------------------------------------------------------------------

const LENGTHS = [
  { value: '25', label: '25 min' },
  { value: '50', label: '50 min' },
  { value: '90', label: '90 min' },
] as const

/** While deep mode runs it takes the top of the page: the goal, what is left, and the way out. */
function DeepRunning() {
  const deep = useSnapshotPart((s) => (s.phone?.deep?.active ? s.phone.deep : null))
  const has = useHasFeature('deep')
  const fail = useFail()
  const [busy, setBusy] = useState(false)
  const roomy = useDensity() === 'roomy'
  if (!has || !deep) return null
  return (
    <Section label="Deep mode">
      <div className={`${CARD} flex flex-col gap-1.5 ${roomy ? 'px-[26px] py-6' : 'px-5 py-4'}`}>
        <div className={`display leading-snug ${roomy ? 'text-[28px]' : 'text-[22px]'}`}>{deep.goal || 'Focus'}</div>
        {deep.endsAt ? <Countdown endsAt={deep.endsAt} /> : null}
        <div className="text-[13px] text-ink/55">
          {deep.endsAt ? `Notifications wait here until ${clockOf(deep.endsAt)}, and the apps you chose stay closed on both screens.` : 'Notifications wait here, and the apps you chose stay closed on both screens.'}
        </div>
        <div className={roomy ? 'mt-3' : 'mt-1.5'}>
          <CardButton
            icon={StopIcon}
            disabled={busy}
            onClick={() => {
              setBusy(true)
              void request('deep.end', {})
                .catch(fail)
                .finally(() => setBusy(false))
            }}
          >
            End deep mode
          </CardButton>
        </div>
      </div>
    </Section>
  )
}

/** Ticks every second, only while deep mode runs. */
function Countdown({ endsAt }: { endsAt: number }) {
  const now = useNow(1000)
  // The phone sends only the end; the length it most likely started with gives the bar its start.
  const startedAt = useMemo(() => endsAt - deepSpanMs(endsAt - Date.now()), [endsAt])
  const leftMs = Math.max(0, endsAt - now)
  const minutes = Math.floor(leftMs / 60_000)
  const seconds = Math.floor((leftMs % 60_000) / 1000)
  const span = Math.max(1, endsAt - startedAt)
  const roomy = useDensity() === 'roomy'
  return (
    <>
      <div className={`font-mono font-light leading-[1.1] tracking-tight tabular-nums ${roomy ? 'text-[64px]' : 'text-[44px]'}`}>
        {minutes}:{String(seconds).padStart(2, '0')}
      </div>
      <div className="mb-1.5 mt-2">
        <div className="h-1 overflow-hidden rounded-full bg-ink/[0.12]">
          <div className="h-full rounded-full bg-ink/80 transition-[width] duration-1000 ease-linear" style={{ width: `${Math.min(100, ((now - startedAt) / span) * 100)}%` }} />
        </div>
      </div>
    </>
  )
}

// ---- focus -----------------------------------------------------------------------

/** What reaches you: deep mode, the phone's sound, Do not disturb and the profile. */
function Focus() {
  const connected = useSnapshotPart((s) => !!s.phone?.connected)
  const deepOffered = useOffers('deep')
  const deepOn = useSnapshotPart((s) => !!s.phone?.deep?.active)
  const deviceOffered = useOffers('device')
  const device = useSnapshotPart((s) => s.phone?.device ?? null)
  const profilesOffered = useOffers('profiles')
  const profile = useSnapshotPart((s) => s.phone?.profile ?? null)
  const density = useDensity()
  const fail = useFail()
  const showDeep = deepOffered && !deepOn
  const showDevice = deviceOffered && !!device
  const showProfile = profilesOffered && !!profile && profile.profiles.length > 1
  if (!showDeep && !showDevice && !showProfile) return null
  const roomy = density === 'roomy'
  return (
    <Section label="Focus" dim={!connected}>
      <div className={`${CARD} flex flex-col ${roomy ? 'gap-4 p-[18px]' : 'gap-3 p-4'}`}>
        {showDeep ? <DeepStart /> : null}
        {showDeep && (showDevice || showProfile) ? <div className="h-px bg-ink/[0.07]" /> : null}
        {showDevice && device ? (
          <>
            <Labeled label="Ringer" short="Ringer">
              <Segmented label="Ringer" tall={roomy} options={roomy ? RINGERS : RINGERS.map(({ value, label }) => ({ value, label }))} value={device.ringer} onChange={(mode) => void request('ringer.set', { mode }).catch(fail)} />
            </Labeled>
            <div className="flex items-center gap-3">
              <span aria-hidden className="flex text-ink/70">
                <Icon icon={Moon02Icon} size={18} />
              </span>
              <div className="min-w-0 flex-1">
                <div className="text-[15px] font-medium">Do not disturb</div>
                <div className="truncate text-[13px] text-ink/55">{device.dndSync === false ? 'Only the phone goes quiet' : 'This computer goes quiet too'}</div>
              </div>
              <Switch label="Do not disturb" checked={device.dnd} onChange={(on) => void request('dnd.set', { on }).catch(fail)} />
            </div>
          </>
        ) : null}
        {showProfile && profile ? (
          <Labeled label="Profile">
            <Segmented
              label="Profile"
              tall={roomy}
              options={profile.profiles.map((p) => ({ value: p.id, label: p.name }))}
              value={profile.id}
              onChange={(id) => void request('profile.set', { profileId: id }).catch(fail)}
            />
          </Labeled>
        ) : null}
      </div>
    </Section>
  )
}

/** A Focus setting: its name over its choices, or beside them, by its [short] name, on a short window. */
function Labeled({ label, short = label, children }: { label: string; short?: string; children: ReactNode }) {
  const roomy = useDensity() === 'roomy'
  if (roomy) {
    return (
      <div className="flex flex-col gap-2">
        <span className="px-0.5 text-[15px] font-medium">{label}</span>
        {children}
      </div>
    )
  }
  // Beside only where the choices still have room; a narrow column keeps them under.
  return (
    <div className="@container">
      <div className="flex flex-col gap-1.5 @min-[280px]:flex-row @min-[280px]:items-center @min-[280px]:gap-3">
        <span className="shrink-0 whitespace-nowrap px-0.5 text-[15px] font-medium @min-[280px]:hidden">{label}</span>
        <span className="hidden w-[62px] shrink-0 whitespace-nowrap px-0.5 text-[15px] font-medium @min-[280px]:inline">{short}</span>
        <div className="min-w-0 flex-1">{children}</div>
      </div>
    </div>
  )
}

function DeepStart() {
  const connected = useSnapshotPart((s) => !!s.phone?.connected)
  const density = useDensity()
  const fail = useFail()
  const [goal, setGoal] = useKept('deepGoal', '')
  const [length, setLength] = useKept<'25' | '50' | '90'>('deepLength', '25')
  const [busy, setBusy] = useState(false)
  const start = async () => {
    setBusy(true)
    try {
      await request('deep.start', { goal: goal.trim() || undefined, minutes: Number(length) as 25 | 50 | 90 })
      setGoal('')
    } catch (error) {
      fail(error)
    } finally {
      setBusy(false)
    }
  }
  const roomy = density === 'roomy'
  return (
    <div className={`flex flex-col ${roomy ? 'gap-2.5' : 'gap-2'}`}>
      <div className="flex items-baseline justify-between gap-x-3 px-0.5">
        <span className="shrink-0 text-[15px] font-medium">Deep mode</span>
        <span className="truncate text-[13px] text-ink/55">Holds notifications, closes chosen apps</span>
      </div>
      <PillField value={goal} onChange={setGoal} onSubmit={() => void start()} placeholder="What will you work on?" small={!roomy} />
      <div className="flex items-center gap-2.5">
        <div className="min-w-0 flex-1">
          <Segmented label="How long" tall={roomy} options={[...LENGTHS]} value={length} onChange={setLength} />
        </div>
        <SolidButton disabled={busy || !connected} small={!roomy} onClick={() => void start()}>
          Start
        </SolidButton>
      </div>
    </div>
  )
}

// ---- send and do -------------------------------------------------------------------

/** Everything you push to the phone: a link or text, files, and the phone's camera. */
function SendAndDo() {
  const toast = useToast()
  const files = useRef<HTMLInputElement>(null)
  const [text, setText] = useKept('sendText', '')
  const connected = useSnapshotPart((s) => !!s.phone?.connected)
  const phoneName = useSnapshotPart((s) => s.phone?.name ?? '')
  const filesOffered = useOffers('files')
  const cameraOffered = useOffers('camera')
  const density = useDensity()
  const roomy = density === 'roomy'
  const tiny = density === 'tiny'
  const send = async () => {
    if (!text.trim()) return
    const kind = await calm.invoke('sendText', text)
    toast(kind === 'link' ? 'Opened on the phone' : 'Copied on the phone')
    setText('')
  }
  return (
    <Section label="Send and do" dim={!connected}>
      <div className={`${CARD} flex flex-col ${roomy ? 'gap-3.5 p-[18px]' : 'gap-2.5 p-4'}`}>
        {/* On a tiny window the field and the tiles share one line, the tiles as named round buttons. */}
        <div className={tiny ? 'flex items-center gap-1.5' : 'contents'}>
          <div className={tiny ? 'min-w-0 flex-1' : 'contents'}>
            <PillField
              value={text}
              onChange={setText}
              onSubmit={() => void send()}
              placeholder="Paste a link to open it on the phone, or text to copy it there"
              small={!roomy}
              trailing={<RoundButton icon={ArrowUp02Icon} label="Send to the phone" size={roomy ? 38 : 32} active={!!text.trim()} onClick={() => void send()} />}
            />
          </div>
          {filesOffered || cameraOffered ? (
            <div className={tiny ? 'flex shrink-0 items-center gap-1.5' : `grid grid-cols-2 ${roomy ? 'gap-2.5' : 'gap-2'}`}>
              {filesOffered ? <ActionTile icon={File01Icon} label="Send files" sub="Or drop them anywhere here" onClick={() => files.current?.click()} /> : null}
              {cameraOffered ? <CameraTiles Tile={ActionTile} /> : null}
            </div>
          ) : null}
        </div>
        <input
          ref={files}
          type="file"
          multiple
          hidden
          onChange={(e) => {
            const paths = [...(e.target.files ?? [])].map((f) => calm.pathForFile(f))
            if (paths.length) {
              void calm.invoke('sendFiles', paths)
              toast(sendingLine(paths.length, phoneName))
            }
            e.target.value = ''
          }}
        />
      </div>
    </Section>
  )
}

/** A labeled tile: an icon, what it does, and where the result goes. On a short window, one line with the icon. */
function ActionTile({ icon, label, sub, busy = false, onClick }: CameraTileProps) {
  const density = useDensity()
  const look = busy ? 'bg-surface-strong liquid:glass liquid:bg-surface-strong' : 'bg-ink/[0.06] hover:bg-surface-strong liquid:glass liquid:hover:bg-surface-strong'
  if (density === 'tiny') {
    // Beside the field: a round button, named by its tooltip.
    return (
      <Tooltip>
        <TooltipTrigger asChild>
          <button onClick={onClick} aria-busy={busy || undefined} aria-label={label} className={`grid h-10 w-10 shrink-0 place-items-center rounded-full transition-colors ${look}`}>
            <Icon icon={icon} size={18} />
          </button>
        </TooltipTrigger>
        <TooltipContent>{busy ? sub : `${label}: ${sub}`}</TooltipContent>
      </Tooltip>
    )
  }
  if (density === 'short') {
    // Where the result goes, in a tooltip that keyboard focus opens too.
    return (
      <Tooltip>
        <TooltipTrigger asChild>
          <button onClick={onClick} aria-busy={busy || undefined} className={`flex h-12 min-w-0 items-center gap-2.5 rounded-[14px] px-3 text-left transition-colors ${look}`}>
            <Icon icon={icon} size={18} className="shrink-0" />
            <span className="line-clamp-2 text-[13px] font-medium leading-[1.15]">{busy ? sub : label}</span>
          </button>
        </TooltipTrigger>
        {busy ? null : <TooltipContent>{sub}</TooltipContent>}
      </Tooltip>
    )
  }
  return (
    <button onClick={onClick} aria-busy={busy || undefined} className={`flex min-h-[96px] flex-col items-start gap-2.5 rounded-[18px] p-4 text-left transition-colors ${look}`}>
      <Icon icon={icon} size={20} />
      <span className="flex flex-col gap-0.5">
        <span className="text-[14px] font-medium">{label}</span>
        <span className="text-[12.5px] text-ink/55">{sub}</span>
      </span>
    </button>
  )
}

// ---- away ---------------------------------------------------------------------------

const ROUTE_INFO: Record<PathKind, { title: string; about: string; icon: IconSvgElement }> = {
  lan: { title: `Same ${WIFI}`, about: 'Looks for it on this network', icon: Wifi01Icon },
  tailscale: { title: 'Tailscale', about: 'Reaches it from anywhere when both are signed in', icon: GlobalIcon },
  usb: { title: 'USB cable', about: 'Fastest, needs USB debugging on', icon: UsbIcon },
  relay: { title: 'Relay', about: 'Reaches it from anywhere when both are signed in with Google', icon: CloudServerIcon },
}

/** While away: each route CalmOS tries and what it found the last time. */
function Routes() {
  const routes = useSnapshotPart((s) => s.routes)
  const hint = useSnapshotPart((s) => s.routeHint)
  const pad = useRowPad()
  return (
    <Section label="How CalmOS is looking for it">
      <div className={`${CARD} overflow-hidden [&>*+*]:border-t [&>*+*]:border-ink/[0.07]`}>
        {routes.map((route) => {
          const info = ROUTE_INFO[route.path]
          return (
            <div key={route.path} className={`flex items-center gap-3.5 ${pad}`}>
              <span aria-hidden className="flex text-ink/70">
                <Icon icon={info.icon} size={18} />
              </span>
              <div className="min-w-0 flex-1">
                <div className="text-[14.5px]">{info.title}</div>
                <div className="truncate text-[13px] text-ink/55">{info.about}</div>
              </div>
              <span className="shrink-0 text-right text-[13px] text-ink/60">{route.result}</span>
            </div>
          )
        })}
        {hint ? (
          <div className={pad}>
            <div className="text-[13px] font-semibold text-ink/55">Things to check</div>
            <div className="pt-0.5 text-[14px]">{hint}</div>
          </div>
        ) : null}
      </div>
    </Section>
  )
}

/** While away: what still works here, and replies that wait for the phone. */
function StillHere() {
  const name = useSnapshotPart((s) => s.phone?.name || 'the phone')
  const features = useSnapshotPart((s) => s.phone?.features ?? [])
  const unshared = useUnshared()
  const held = useSnapshotPart((s) => s.held.length)
  return (
    <Section label={`While ${name} is away`}>
      <div className={`${CARD} flex flex-col gap-1.5 px-5 py-[18px]`}>
        <div className="text-[15px]">{awayKeepsLine(features, unshared)}</div>
        <div className="text-[13px] text-ink/55">Screen time and Settings work without the phone.</div>
        {held ? <div className="text-[13px] text-ink/55">{held === 1 ? '1 reply waits' : `${held} replies wait`} to send when it's back.</div> : null}
      </div>
    </Section>
  )
}

/** Which return Home already welcomed, so it does once. */
let welcomed: number | null = null

/** After a long away, the first Home view says what came in meanwhile (DL-2). Until Home is left. */
function WelcomeBack() {
  const backFrom = useSnapshotPart((s) => s.phone?.backFrom ?? null)
  const name = useSnapshotPart((s) => s.phone?.name ?? '')
  const [shown, setShown] = useKept<number | null>('welcome', null)
  useEffect(() => {
    if (backFrom === null || backFrom === welcomed) return
    welcomed = backFrom
    setShown(backFrom)
  }, [backFrom, setShown])
  const count = useSnapshotPart((s) => (shown !== null && shown === backFrom ? arrivedSince(s.phone?.notifications ?? [], shown, TEXT_APPS) : 0))
  const line = welcomeLine(count, name)
  if (!line) return null
  return <div className="-mb-2 shrink-0 px-1.5 text-[14px] text-ink/70">{line}</div>
}

/** How long the line about a finished deep mode session stays. */
const DEEP_DONE_SHOWN_MS = 6000

/** One line for a few seconds when a deep mode session ends, on either device: "50 min of deep work." */
function DeepDoneLine() {
  const done = useSnapshotPart((s) => s.phone?.deepDone ?? null)
  const until = done ? done.at + DEEP_DONE_SHOWN_MS : 0
  const [over, setOver] = useState(0)
  useEffect(() => {
    const left = until - Date.now()
    if (left <= 0) return
    const timer = setTimeout(() => setOver(until), left)
    return () => clearTimeout(timer)
  }, [until])
  if (!done || over === until || until <= Date.now()) return null
  return (
    <motion.div initial={{ opacity: 0 }} animate={{ opacity: 1 }} transition={softSpring} className="-mb-2 shrink-0 px-1.5 text-[14px] text-ink/70">
      {deepDoneLine(done.minutes)}
    </motion.div>
  )
}

/** The caption over the dimmed cards while away. */
function Away() {
  const name = useSnapshotPart((s) => s.phone?.name ?? 'the phone')
  return <div className="-mb-3 px-1.5 text-[13px] text-ink/55">These come back when {name} reconnects</div>
}
