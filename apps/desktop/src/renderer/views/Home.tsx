import {
  ArrowRight01Icon,
  ArrowUp02Icon,
  Call02Icon,
  CheckmarkCircle02Icon,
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
import { useEffect, useMemo, useRef, useState, type ReactNode } from 'react'
import type { PathKind, Transfer } from '../../shared/bridge'
import { batteryLine, batteryLow, CODE_FRESH_MS, deepSpanMs, initialOf, needsRows, newNotifsLine, notifGroups, notifPreview, phoneStatusLine, TEXT_APPS, unreadTextsLine, unreadThreads, type NotifGroup } from '../../shared/home'
import { delayWords, elapsedWords, sharingFor } from '../../shared/mirrorsummary'
import type { Feature, MediaAction, Notif, Ringer, SmsThread } from '../../shared/protocol'
import { calm, request, RequestError, useHasFeature, useNow, useRequest, useSnapshotPart } from '../lib/calm'
import { bytesLabel, sendingLine, sinceLabel } from '../lib/format'
import { useNavigate } from '../lib/nav'
import { threadTitle } from '../lib/texts'
import { CameraTiles, type CameraTileProps } from './CameraTiles'
import { textBack } from './Messages'
import { openAddPhoneNext } from './Settings'
import { Empty, Icon, Page, PhoneImage, Pill, PillField, RoundButton, Segmented, SolidButton, softSpring, Switch, useToast } from '../ui/kit'

/*
 * Home answers four questions, top to bottom: is my phone OK (the phone
 * card), what needs me (Needs you), what is going on (Now), and what do I
 * want to do (Focus, Send and do). Every control says what it does.
 */

const clockOf = (time: number) => new Date(time).toLocaleTimeString([], { hour: 'numeric', minute: '2-digit' })

/** A feature the phone offers, connected or not: away, the cards keep their shape, dimmed. */
function useOffers(feature: Feature): boolean {
  return useSnapshotPart((s) => !!s.phone?.features.includes(feature))
}

/** Whether there is any phone to show; with none paired, Home asks to pair one. */
export function Home() {
  const hasPhone = useSnapshotPart((s) => !!s.phone)
  const connected = useSnapshotPart((s) => !!s.phone?.connected)
  const navigate = useNavigate()
  if (!hasPhone) {
    return (
      <Page title="CalmOS">
        <Empty
          title="Your phone, calmly, on this computer"
          body="Notifications, codes, texts, files and deep mode on both screens."
          action={
            <SolidButton
              onClick={() => {
                openAddPhoneNext()
                navigate('settings')
              }}
            >
              Pair your phone
            </SolidButton>
          }
        />
      </Page>
    )
  }
  return (
    <div className="scroll h-full px-6 pb-32 pt-2">
      <div className="mx-auto flex max-w-6xl flex-col gap-5">
        <PhoneCard />
        <div className="flex flex-wrap items-start gap-5">
          <div className="flex min-w-0 flex-[999_1_480px] flex-col gap-5">
            {connected ? (
              <>
                <DeepRunning />
                <NeedsYou />
                <Now />
              </>
            ) : (
              <>
                <Routes />
                <StillHere />
              </>
            )}
          </div>
          <div className="flex min-w-0 flex-[1_1_360px] flex-col gap-5">
            {connected ? null : <Away />}
            <Focus />
            <SendAndDo />
          </div>
        </div>
      </div>
    </div>
  )
}

// ---- pieces ----------------------------------------------------------------

/** The flat card every Home section sits on; in Liquid glass, a rim like the other cards. */
const CARD = 'rounded-[22px] bg-ink/[0.07] liquid:bg-surface liquid:glass-rim'
/** A control's surface: a quiet fill, glass in Liquid glass. */
const CONTROL = 'bg-surface hover:bg-surface-strong liquid:glass liquid:hover:bg-surface-strong'

function Section({ label, children, dim = false }: { label: ReactNode; children: ReactNode; dim?: boolean }) {
  return (
    <motion.section layout="position" transition={softSpring} className={dim ? 'pointer-events-none opacity-40' : ''} inert={dim || undefined}>
      <h2 className="px-1.5 pb-2.5 text-[13px] font-semibold text-ink/45">{label}</h2>
      {children}
    </motion.section>
  )
}

/** A big pill for the phone card: solid for the main action, else a quiet glass one. */
function CardButton({ icon, children, onClick, solid = false, disabled }: { icon?: IconSvgElement; children: ReactNode; onClick: () => void; solid?: boolean; disabled?: boolean }) {
  return (
    <button
      onClick={onClick}
      disabled={disabled}
      className={`inline-flex h-11 shrink-0 items-center gap-2 rounded-full px-[18px] text-[14px] font-medium transition-[background-color,opacity] disabled:opacity-40 ${solid ? 'bg-ink text-bg hover:opacity-90' : CONTROL}`}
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
  return (
    <span className={`inline-flex h-8 shrink-0 items-center gap-1.5 whitespace-nowrap rounded-full px-3 text-[13px] ${TONE[tone]}`}>
      {icon ? <Icon icon={icon} size={15} /> : null}
      {children}
    </span>
  )
}

/** A pressed-or-not pill for the phone screen's state; red only for a recording. */
function StateToggle({ icon, children, on, onClick, red = false, disabled }: { icon: IconSvgElement; children: ReactNode; on: boolean; onClick: () => void; red?: boolean; disabled?: boolean }) {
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
      className={`inline-flex h-[38px] shrink-0 items-center gap-2 rounded-full px-4 text-[13.5px] font-medium transition-colors disabled:opacity-40 ${look}`}
    >
      <Icon icon={icon} size={16} />
      {children}
    </button>
  )
}

/** A round badge for a row: an icon on a soft disc. */
function Badge({ icon }: { icon: IconSvgElement }) {
  return (
    <span aria-hidden className="grid h-10 w-10 shrink-0 place-items-center rounded-full bg-ink/[0.09] liquid:bg-surface liquid:glass-rim">
      <Icon icon={icon} size={19} />
    </span>
  )
}

/** One Needs you row: a badge, what it is, and its actions. */
function NeedRow({ icon, title, sub, actions, top = false }: { icon: IconSvgElement; title: ReactNode; sub?: ReactNode; actions?: ReactNode; top?: boolean }) {
  return (
    <div className={`flex items-center gap-3.5 px-[18px] py-3.5 ${top ? 'items-start' : ''}`}>
      <Badge icon={icon} />
      <div className="min-w-0 flex-1">
        <div className="truncate text-[15px]">{title}</div>
        {sub ? <div className="mt-0.5 truncate text-[13px] text-ink/55">{sub}</div> : null}
      </div>
      {actions ? <div className="flex shrink-0 items-center gap-2">{actions}</div> : null}
    </div>
  )
}

/** Shows what failed in a toast: the phone's own words when it gave some. */
function useFail() {
  const toast = useToast()
  return (error: unknown) =>
    toast(error instanceof RequestError && error.code === 'denied' ? 'Allow this on the phone first' : error instanceof RequestError && error.message ? error.message : 'The phone could not do that')
}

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
  const needs = useNeeds().rows
  // Away, the countdown to the next try ticks each second; connected, a minute is enough.
  const now = useNow(connected ? 60_000 : 1000)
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
    <section aria-label="Phone" className={`${CARD} flex flex-wrap items-center gap-x-7 gap-y-5 px-[26px] py-6`}>
      <div className="flex min-w-0 flex-[1_1_440px] flex-col gap-3">
        <div className="flex items-center gap-2 text-[13px] text-ink/70">
          <span className={`h-2 w-2 shrink-0 rounded-full ${connected ? 'bg-ink' : 'bg-ink/30'}`} />
          <span className="truncate">{status}</span>
        </div>
        <h1 className="display truncate text-[42px] leading-[1.05]">{name}</h1>
        {chips.length ? <div className="flex flex-wrap gap-2">{chips}</div> : null}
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
  return (
    <>
      {hasScreen ? (
        <CardButton solid icon={SmartPhone01Icon} onClick={() => void calm.invoke('openMirror')}>
          Show phone screen
        </CardButton>
      ) : null}
      {hasDevice ? <RingButton {...ring} solid={!hasScreen} /> : null}
    </>
  )
}

/** While the phone screen window is open: back to it, or stop the share; Stop ringing stays while the phone rings. */
function MirrorButtons(ring: Ringing) {
  return (
    <>
      <CardButton solid icon={SquareArrowUp02Icon} onClick={() => void calm.invoke('mirrorHome', 'front')}>
        Bring to front
      </CardButton>
      <CardButton icon={StopIcon} onClick={() => void calm.invoke('mirrorHome', 'stop')}>
        Stop sharing
      </CardButton>
      {ring.ringing ? <RingButton {...ring} /> : null}
    </>
  )
}

/** Control, Sound and Recording of the phone screen window, each saying what it is. */
function MirrorToggles() {
  const mirror = useSnapshotPart((s) => s.mirror)
  const soundOffered = useHasFeature('mirror.audio')
  const now = useNow(mirror.recordingSince ? 1000 : 60_000)
  const recording = mirror.recordingSince !== null
  return (
    <div className="flex flex-wrap gap-2">
      <StateToggle
        icon={TouchInteraction01Icon}
        on={mirror.control}
        disabled={!mirror.control}
        onClick={() => void calm.invoke('mirrorHome', 'control')}
      >
        {mirror.control ? 'Control on' : 'Control off'}
      </StateToggle>
      {soundOffered ? (
        // The saved choice, as the window's speaker button shows it; the click flips that choice.
        <StateToggle icon={mirror.soundChoice ? VolumeHighIcon : VolumeOffIcon} on={mirror.soundChoice} onClick={() => void calm.invoke('mirrorHome', 'sound')}>
          {mirror.soundChoice ? 'Sound on' : 'Sound off'}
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
  const hasSms = useHasFeature('sms')
  const hasNotifs = useHasFeature('notifications')
  // Same request and cache as the Messages page and the dock, so all three agree.
  const [threads] = useRequest('sms.threads', hasSms ? { limit: 60 } : null)
  const now = useNow(30_000)
  const code = otp && now - otp.time <= CODE_FRESH_MS ? otp : null
  const unread = threads.state === 'ready' ? unreadThreads(threads.data.threads) : []
  // The texts show on their own row, so their app's notifications do not show twice.
  const groups = hasNotifs ? notifGroups(notifications ?? [], unread.length ? TEXT_APPS : undefined) : []
  // A send that stopped, among the latest few.
  const failed = transfers.slice(0, 5).filter((t) => t.direction === 'out' && t.state === 'failed')
  const rows = needsRows({ call: !!call, code: !!code, unreadTexts: unread.length, failedSends: failed.length, notifGroups: groups.length })
  return { call, code, unread, groups, failed, rows }
}

function NeedsYou() {
  const { call, code, unread, groups, failed, rows } = useNeeds()
  const deep = useSnapshotPart((s) => !!s.phone?.deep?.active)
  return (
    <Section label={rows ? `Needs you · ${rows}` : 'Needs you'}>
      {rows ? (
        <div className={`${CARD} overflow-hidden [&>*+*]:border-t [&>*+*]:border-ink/[0.07]`}>
          <AnimatePresence initial={false}>
            {call ? <Appear key="call"><CallRow /></Appear> : null}
            {code ? <Appear key="code"><CodeRow /></Appear> : null}
            {unread.length ? <Appear key="texts"><TextsRow threads={unread} /></Appear> : null}
            {failed.map((t) => (
              <Appear key={t.id}>
                <FailedRow transfer={t} />
              </Appear>
            ))}
            {groups.length ? <Appear key="notifs"><NotifsRow groups={groups} /></Appear> : null}
          </AnimatePresence>
        </div>
      ) : (
        <div className={`${CARD} flex items-center gap-3.5 px-[22px] py-5`}>
          <Badge icon={CheckmarkCircle02Icon} />
          <div className="min-w-0">
            <div className="text-[16px]">Nothing needs you</div>
            <div className="text-[13px] text-ink/55">
              {deep ? 'Codes and calls still show up here. Everything else waits until you are done.' : 'New codes, calls, texts and notifications show up here first.'}
            </div>
          </div>
        </div>
      )}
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

function CodeRow() {
  const otp = useSnapshotPart((s) => s.phone?.otp ?? null)
  const toast = useToast()
  if (!otp) return null
  return (
    <NeedRow
      icon={Key01Icon}
      title={<span className="selectable font-mono text-[26px] font-light tracking-[0.16em]">{otp.code}</span>}
      sub={`Code from ${otp.appName}, already copied, ${sinceLabel(otp.time)}`}
      actions={
        <Pill
          onClick={() => {
            void navigator.clipboard.writeText(otp.code)
            toast('Copied')
          }}
        >
          <Icon icon={Copy01Icon} size={15} />
          Copy
        </Pill>
      }
    />
  )
}

/** Shown before Open all: enough to see who wrote, short enough to stay calm. */
const SHOWN_PEOPLE = 3
const SHOWN_APPS = 3

/** Unread texts by person: who, their newest message, when, and a Reply that opens the conversation. */
function TextsRow({ threads }: { threads: SmsThread[] }) {
  const navigate = useNavigate()
  const shown = threads.slice(0, SHOWN_PEOPLE)
  const reply = (thread: SmsThread) => {
    // One person opens with the text field ready; a group thread opens by its thread, as it has no one number.
    textBack(thread.address, thread.name, thread.group ? thread.threadId : undefined)
    navigate('messages')
  }
  return (
    <div className="px-[18px] py-3.5">
      <div className="flex items-center gap-3.5">
        <Badge icon={Message01Icon} />
        <div className="min-w-0 flex-1 text-[15px]">{unreadTextsLine(threads.length)}</div>
        <Pill onClick={() => navigate('messages')}>Open Messages</Pill>
      </div>
      <ul className="mt-2 flex flex-col pl-[54px]">
        {shown.map((thread) => {
          const title = threadTitle(thread)
          return (
            <li key={thread.threadId} className="group flex items-center gap-3 rounded-[14px] py-2">
              <span aria-hidden className="grid h-8 w-8 shrink-0 place-items-center rounded-full bg-ink/[0.09] text-[13px] font-medium liquid:bg-surface liquid:glass-rim">
                {initialOf(title)}
              </span>
              <button onClick={() => reply(thread)} className="min-w-0 flex-1 text-left">
                <div className="flex items-baseline gap-2">
                  <span className="truncate text-[14.5px] font-medium">{title}</span>
                  <span className="shrink-0 text-[12.5px] text-ink/45">{sinceLabel(thread.time)}</span>
                  <span aria-label="Unread" className="h-1.5 w-1.5 shrink-0 self-center rounded-full bg-ink" />
                </div>
                <div className="truncate text-[13px] text-ink/60">{thread.snippet}</div>
              </button>
              <Pill onClick={() => reply(thread)}>Reply</Pill>
            </li>
          )
        })}
      </ul>
      {threads.length > shown.length ? <div className="pl-[54px] pt-1 text-[12.5px] text-ink/45">and {threads.length - shown.length} more on the Messages page</div> : null}
    </div>
  )
}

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
  const total = groups.reduce((n, g) => n + g.count, 0)
  const shown = groups.slice(0, SHOWN_APPS)
  return (
    <div className="px-[18px] py-3.5">
      <div className="flex items-center gap-3.5">
        <Badge icon={InboxIcon} />
        <div className="min-w-0 flex-1 text-[15px]">{newNotifsLine(total)}</div>
        <Pill onClick={() => navigate('notifications')}>Open all</Pill>
      </div>
      <ul className="mt-2 flex flex-col pl-[54px]">
        {shown.map((group) => (
          <NotifGroupRow key={group.pkg} group={group} />
        ))}
      </ul>
      {groups.length > shown.length ? (
        <div className="pl-[54px] pt-1 text-[12.5px] text-ink/45">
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
  const [replyingTo, setReplyingTo] = useState<Notif | null>(null)
  const [text, setText] = useState('')
  const [sending, setSending] = useState(false)
  const preview = notifPreview(group.newest)
  const replyTo = group.replyTo
  const send = async () => {
    const target = replyingTo
    if (!target || !text.trim()) return
    setSending(true)
    try {
      await request('notif.reply', { key: target.key, text: text.trim() })
      setText('')
      setReplyingTo(null)
      toast('Sent')
    } catch (error) {
      fail(error)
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
            <span className="ml-auto shrink-0 text-[12.5px] text-ink/45">{sinceLabel(group.time)}</span>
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
  if (!updates.length && !playing && !transfers.length) return null
  return (
    <Section label="Now">
      <div className={`${CARD} overflow-hidden [&>*+*]:border-t [&>*+*]:border-ink/[0.07]`}>
        {playing ? <NowPlaying /> : null}
        {updates.map((item) => (
          <div key={item.key} className="flex items-center gap-3.5 px-[18px] py-3.5">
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
  if (!media) return null
  const control = (action: MediaAction) => void request('media.control', { action }).catch(() => toast('The phone did not respond'))
  return (
    <div className="flex items-center gap-3.5 px-[18px] py-3.5">
      {media.art ? (
        // Main swaps the phone's base64 art for a calmimg:// URL (main/mediaart.ts).
        <img src={media.art} className="h-14 w-14 shrink-0 rounded-[14px] object-cover" alt="" />
      ) : (
        <div className="grid h-14 w-14 shrink-0 place-items-center rounded-[14px] bg-surface text-ink/40">♪</div>
      )}
      <div className="min-w-0 flex-1">
        <div className="truncate text-[15px]">{media.title ?? 'Unknown'}</div>
        <div className="truncate text-[13px] text-ink/55">{[media.artist, media.playing ? `Playing on ${phoneName}` : `Paused on ${phoneName}`].filter(Boolean).join(' · ')}</div>
      </div>
      <div className="flex shrink-0 items-center gap-1.5">
        <RoundButton icon={VolumeLowIcon} label="Volume down" size={32} onClick={() => control('volume_down')} />
        <RoundButton icon={PreviousIcon} label="Previous" size={38} onClick={() => control('prev')} />
        <RoundButton icon={media.playing ? PauseIcon : PlayIcon} label={media.playing ? 'Pause' : 'Play'} active size={44} onClick={() => control(media.playing ? 'pause' : 'play')} />
        <RoundButton icon={NextIcon} label="Next" size={38} onClick={() => control('next')} />
        <RoundButton icon={VolumeHighIcon} label="Volume up" size={32} onClick={() => control('volume_up')} />
      </div>
    </div>
  )
}

function TransferRow({ transfer: t }: { transfer: Transfer }) {
  return (
    <div className="flex items-center gap-3.5 px-[18px] py-3.5">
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
              : `${t.direction === 'in' ? 'Saved in Downloads' : 'Sent'}, ${bytesLabel(t.size)}`}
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
  if (!has || !deep) return null
  return (
    <Section label="Deep mode">
      <div className={`${CARD} flex flex-col gap-1.5 px-[26px] py-6`}>
        <div className="display text-[28px] leading-snug">{deep.goal || 'Focus'}</div>
        {deep.endsAt ? <Countdown endsAt={deep.endsAt} /> : null}
        <div className="text-[13px] text-ink/55">
          {deep.endsAt ? `Notifications wait here until ${clockOf(deep.endsAt)}, and the apps you chose stay closed on both screens.` : 'Notifications wait here, and the apps you chose stay closed on both screens.'}
        </div>
        <div className="mt-3">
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
  return (
    <>
      <div className="font-mono text-[64px] font-light leading-[1.1] tracking-tight tabular-nums">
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
  const fail = useFail()
  const showDeep = deepOffered && !deepOn
  const showDevice = deviceOffered && !!device
  const showProfile = profilesOffered && !!profile && profile.profiles.length > 1
  if (!showDeep && !showDevice && !showProfile) return null
  return (
    <Section label="Focus" dim={!connected}>
      <div className={`${CARD} flex flex-col gap-4 p-[18px]`}>
        {showDeep ? <DeepStart /> : null}
        {showDeep && (showDevice || showProfile) ? <div className="h-px bg-ink/[0.07]" /> : null}
        {showDevice && device ? (
          <>
            <div className="flex flex-col gap-2">
              <span className="px-0.5 text-[15px] font-medium">Phone sound</span>
              <Segmented label="Phone sound" tall options={RINGERS} value={device.ringer} onChange={(mode) => void request('ringer.set', { mode }).catch(fail)} />
            </div>
            <div className="flex items-center gap-3">
              <span aria-hidden className="flex text-ink/70">
                <Icon icon={Moon02Icon} size={18} />
              </span>
              <div className="min-w-0 flex-1">
                <div className="text-[15px] font-medium">Do not disturb</div>
                <div className="text-[13px] text-ink/55">{device.dndSync === false ? 'Only the phone goes quiet' : 'This computer goes quiet too'}</div>
              </div>
              <Switch label="Do not disturb" checked={device.dnd} onChange={(on) => void request('dnd.set', { on }).catch(fail)} />
            </div>
          </>
        ) : null}
        {showProfile && profile ? (
          <div className="flex flex-col gap-2">
            <span className="px-0.5 text-[15px] font-medium">Profile</span>
            <Segmented
              label="Profile"
              tall
              options={profile.profiles.map((p) => ({ value: p.id, label: p.name }))}
              value={profile.id}
              onChange={(id) => void request('profile.set', { profileId: id }).catch(fail)}
            />
          </div>
        ) : null}
      </div>
    </Section>
  )
}

function DeepStart() {
  const connected = useSnapshotPart((s) => !!s.phone?.connected)
  const fail = useFail()
  const [goal, setGoal] = useState('')
  const [length, setLength] = useState<'25' | '50' | '90'>('25')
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
  return (
    <div className="flex flex-col gap-2.5">
      <div className="flex flex-wrap items-baseline justify-between gap-x-3 px-0.5">
        <span className="text-[15px] font-medium">Deep mode</span>
        <span className="text-[13px] text-ink/55">Holds notifications, closes chosen apps</span>
      </div>
      <PillField value={goal} onChange={setGoal} onSubmit={() => void start()} placeholder="What will you work on?" />
      <div className="flex items-center gap-2.5">
        <div className="min-w-0 flex-1">
          <Segmented label="How long" tall options={[...LENGTHS]} value={length} onChange={setLength} />
        </div>
        <SolidButton disabled={busy || !connected} onClick={() => void start()}>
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
  const [text, setText] = useState('')
  const connected = useSnapshotPart((s) => !!s.phone?.connected)
  const phoneName = useSnapshotPart((s) => s.phone?.name ?? '')
  const filesOffered = useOffers('files')
  const cameraOffered = useOffers('camera')
  const send = async () => {
    if (!text.trim()) return
    const kind = await calm.invoke('sendText', text)
    toast(kind === 'link' ? 'Opened on the phone' : 'Copied on the phone')
    setText('')
  }
  return (
    <Section label="Send and do" dim={!connected}>
      <div className={`${CARD} flex flex-col gap-3.5 p-[18px]`}>
        <PillField
          value={text}
          onChange={setText}
          onSubmit={() => void send()}
          placeholder="Paste a link or text for the phone"
          trailing={<RoundButton icon={ArrowUp02Icon} label="Send to the phone" size={38} active={!!text.trim()} onClick={() => void send()} />}
        />
        <div className="text-[12.5px] text-ink/45 px-1 -mt-1.5">A link opens there, text is copied.</div>
        {filesOffered || cameraOffered ? (
          <div className="grid grid-cols-2 gap-2.5">
            {filesOffered ? <ActionTile icon={File01Icon} label="Send files" sub="Or drop them anywhere here" onClick={() => files.current?.click()} /> : null}
            {cameraOffered ? <CameraTiles Tile={ActionTile} /> : null}
          </div>
        ) : null}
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

/** A labeled tile: an icon, what it does, and where the result goes. */
function ActionTile({ icon, label, sub, busy = false, onClick }: CameraTileProps) {
  return (
    <button
      onClick={onClick}
      aria-busy={busy || undefined}
      className={`flex min-h-[96px] flex-col items-start gap-2.5 rounded-[18px] p-4 text-left transition-colors ${busy ? 'bg-surface-strong liquid:glass liquid:bg-surface-strong' : 'bg-ink/[0.06] hover:bg-surface-strong liquid:glass liquid:hover:bg-surface-strong'}`}
    >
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
  lan: { title: 'Same Wi‑Fi', about: 'Looks for it on this network', icon: Wifi01Icon },
  tailscale: { title: 'Tailscale', about: 'Reaches it from anywhere when both are signed in', icon: GlobalIcon },
  usb: { title: 'USB cable', about: 'Fastest, needs USB debugging on', icon: UsbIcon },
}

/** While away: each route CalmOS tries and what it found the last time. */
function Routes() {
  const routes = useSnapshotPart((s) => s.routes)
  return (
    <Section label="How CalmOS is looking for it">
      <div className={`${CARD} overflow-hidden [&>*+*]:border-t [&>*+*]:border-ink/[0.07]`}>
        {routes.map((route) => {
          const info = ROUTE_INFO[route.path]
          return (
            <div key={route.path} className="flex items-center gap-3.5 px-[18px] py-3.5">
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
      </div>
    </Section>
  )
}

function StillHere() {
  return (
    <Section label="Still here while it is away">
      <div className={`${CARD} flex flex-col gap-1.5 px-5 py-[18px]`}>
        <div className="text-[15px]">Messages, calls, photos and lists from before stay on their pages.</div>
        <div className="text-[13px] text-ink/55">Screen time and Settings work without the phone.</div>
      </div>
    </Section>
  )
}

/** The caption over the dimmed cards while away. */
function Away() {
  const name = useSnapshotPart((s) => s.phone?.name ?? 'the phone')
  return <div className="-mb-3 px-1.5 text-[13px] text-ink/55">These come back when {name} reconnects</div>
}
