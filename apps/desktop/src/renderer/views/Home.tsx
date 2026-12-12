import {
  ArrowUp02Icon,
  Copy01Icon,
  File01Icon,
  LocateIcon,
  Moon02Icon,
  NextIcon,
  Notification03Icon,
  NotificationOff03Icon,
  PauseIcon,
  PlayIcon,
  PreviousIcon,
  SmartPhone01Icon,
  UserSwitchIcon,
  VibrateIcon,
  VolumeHighIcon,
  VolumeLowIcon,
} from '@hugeicons/core-free-icons'
import type { IconSvgElement } from '@hugeicons/react'
import { AnimatePresence, motion } from 'motion/react'
import { useId, useRef, useState, type ReactElement, type ReactNode } from 'react'
import type { MediaAction, Ringer } from '../../shared/protocol'
import { calm, request, RequestError, useHasFeature, useNow, useSnapshotPart } from '../lib/calm'
import { bytesLabel, sendingLine } from '../lib/format'
import { useNavigate } from '../lib/nav'
import { openAddPhoneNext } from './Settings'
import { CameraTiles } from './CameraTiles'
import { AwayNote, Empty, Group, GroupLabel, Icon, Page, PhoneImage, Pill, PillField, RoundButton, Row, Segmented, SolidButton, softSpring, spring, useToast } from '../ui/kit'
import { Tooltip, TooltipContent, TooltipTrigger } from '../ui/Tooltip'

export function Home() {
  const phone = useSnapshotPart((s) => s.phone)
  const navigate = useNavigate()
  if (!phone) {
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
    <Page title="Essentials" wide>
      <AwayNote />
      {phone.connected ? (
      <div className="grid gap-x-6 lg:grid-cols-2">
        <div>
          <DeepMode />
          <Otp />
          <LiveUpdates />
          <NowPlaying />
          <SendToPhone />
        </div>
        <div>
          <PhoneControls />
        </div>
      </div>
      ) : null}
    </Page>
  )
}

const LENGTHS = [
  { value: '25', label: '25 min' },
  { value: '50', label: '50 min' },
  { value: '90', label: '90 min' },
] as const

function DeepMode() {
  const phone = useSnapshotPart((s) => s.phone)
  const has = useHasFeature('deep')
  const toast = useToast()
  const [goal, setGoal] = useState('')
  const [length, setLength] = useState<'25' | '50' | '90'>('25')
  const [busy, setBusy] = useState(false)
  if (!has) return null
  const deep = phone?.deep
  const run = async (job: () => Promise<unknown>) => {
    setBusy(true)
    try {
      await job()
    } catch (error) {
      toast(error instanceof RequestError ? error.message : 'Could not reach the phone')
    } finally {
      setBusy(false)
    }
  }
  if (deep?.active) {
    return (
      <section>
        <GroupLabel>Deep mode</GroupLabel>
        <motion.div layout className="rounded-[20px] bg-ink/[0.07] px-5 pb-5 pt-4 liquid:bg-surface liquid:glass-rim">
          <div className="display text-[26px] leading-snug">{deep.goal || 'Focus'}</div>
          {deep.endsAt ? <Countdown endsAt={deep.endsAt} /> : null}
          <div className="mt-1 text-[13px] text-ink/50">Notifications wait here, and the apps you chose stay closed.</div>
          <div className="mt-4">
            <Pill disabled={busy} onClick={() => void run(() => request('deep.end', {}))}>
              End deep mode
            </Pill>
          </div>
        </motion.div>
      </section>
    )
  }
  return (
    <section>
      <GroupLabel>Deep mode</GroupLabel>
      <motion.div layout className="flex flex-col gap-3 rounded-[20px] bg-ink/[0.07] p-4 liquid:bg-surface liquid:glass-rim">
        <PillField value={goal} onChange={setGoal} placeholder="What will you work on?" />
        <div className="flex items-center gap-3">
          <div className="flex-1">
            <Segmented options={[...LENGTHS]} value={length} onChange={setLength} />
          </div>
          <SolidButton
            disabled={busy || !phone?.connected}
            onClick={() =>
              void run(async () => {
                await request('deep.start', { goal: goal.trim() || undefined, minutes: Number(length) as 25 | 50 | 90 })
                setGoal('')
              })
            }
          >
            Start
          </SolidButton>
        </div>
      </motion.div>
    </section>
  )
}

/** Ticks every second, only while deep mode runs. */
function Countdown({ endsAt }: { endsAt: number }) {
  const now = useNow(1000)
  const leftMs = Math.max(0, endsAt - now)
  const minutes = Math.floor(leftMs / 60_000)
  const seconds = Math.floor((leftMs % 60_000) / 1000)
  return (
    <div className="mt-1 font-mono text-[40px] font-light tabular-nums tracking-tight">
      {minutes}:{String(seconds).padStart(2, '0')}
    </div>
  )
}

function Otp() {
  const otp = useSnapshotPart((s) => s.phone?.otp)
  const now = useNow(10_000)
  const toast = useToast()
  if (!otp || now - otp.time > 10 * 60_000) return null
  return (
    <section>
      <GroupLabel>Latest code</GroupLabel>
      <Group>
        <Row
          title={<span className="selectable font-mono text-[22px] tracking-[0.18em]">{otp.code}</span>}
          sub={`From ${otp.appName}, copied`}
          trailing={
            <RoundButton
              icon={Copy01Icon}
              label="Copy"
              onClick={() => {
                void navigator.clipboard.writeText(otp.code)
                toast('Copied')
              }}
            />
          }
        />
      </Group>
    </section>
  )
}

/** The phone's live notifications, as its home line shows them: rides and orders first. */
function LiveUpdates() {
  const items = useSnapshotPart((s) => s.phone?.liveUpdates)
  const has = useHasFeature('notifications')
  if (!has || !items?.length) return null
  return (
    <Group label="Live">
      {items.map((item) => (
        <Row
          key={item.key}
          leading={<PhoneImage kind="icon" id={item.pkg} className="h-8 w-8 shrink-0 rounded-[9px]" />}
          title={item.title}
          sub={[item.status, item.percent == null ? null : `${item.percent}%`, item.appName].filter(Boolean).join(' · ')}
        />
      ))}
    </Group>
  )
}

function NowPlaying() {
  const media = useSnapshotPart((s) => s.phone?.media)
  const has = useHasFeature('media')
  const toast = useToast()
  if (!has || !media) return null
  const control = (action: MediaAction) =>
    void request('media.control', { action }).catch(() => toast('The phone did not respond'))
  return (
    <section>
      <GroupLabel>Now playing</GroupLabel>
      <motion.div layout className="flex items-center gap-4 rounded-[20px] bg-ink/[0.07] p-3 pr-4 liquid:bg-surface liquid:glass-rim">
        {media.art ? (
          // Main swaps the phone's base64 art for a calmimg:// URL (main/mediaart.ts).
          <img src={media.art} className="h-16 w-16 shrink-0 rounded-[14px] object-cover" alt="" />
        ) : (
          <div className="grid h-16 w-16 shrink-0 place-items-center rounded-[14px] bg-surface text-ink/40">♪</div>
        )}
        <div className="min-w-0 flex-1">
          <div className="truncate text-[15px]">{media.title ?? 'Unknown'}</div>
          <div className="truncate text-[12.5px] text-ink/50">{[media.artist, media.appName].filter(Boolean).join(', ')}</div>
        </div>
        <div className="flex items-center gap-1.5">
          <RoundButton icon={PreviousIcon} label="Previous" size={36} onClick={() => control('prev')} />
          <RoundButton icon={media.playing ? PauseIcon : PlayIcon} label={media.playing ? 'Pause' : 'Play'} active size={42} onClick={() => control(media.playing ? 'pause' : 'play')} />
          <RoundButton icon={NextIcon} label="Next" size={36} onClick={() => control('next')} />
          <RoundButton icon={VolumeLowIcon} label="Volume down" size={32} onClick={() => control('volume_down')} />
          <RoundButton icon={VolumeHighIcon} label="Volume up" size={32} onClick={() => control('volume_up')} />
        </div>
      </motion.div>
    </section>
  )
}

const RINGERS: { value: Ringer; label: string; icon: IconSvgElement }[] = [
  { value: 'normal', label: 'Ring', icon: Notification03Icon },
  { value: 'vibrate', label: 'Vibrate', icon: VibrateIcon },
  { value: 'silent', label: 'Silent', icon: NotificationOff03Icon },
]

function Tip({ tip, children }: { tip: ReactNode; children: ReactElement }) {
  return (
    <Tooltip>
      <TooltipTrigger asChild>{children}</TooltipTrigger>
      <TooltipContent>{tip}</TooltipContent>
    </Tooltip>
  )
}

/** A round quick tile. `on` makes it a toggle and fills it with ink. */
function Tile({ icon, label, tip, on, onClick, children }: { icon: IconSvgElement; label: string; tip: ReactNode; on?: boolean; onClick: () => void; children?: ReactNode }) {
  return (
    <Tip tip={tip}>
      <button
        aria-label={label}
        aria-pressed={on}
        onClick={onClick}
        className={`inline-flex h-11 min-w-11 shrink-0 items-center justify-center gap-2 rounded-full text-[14px] font-medium transition-colors ${children ? 'pl-3.5 pr-4' : ''} ${on ? 'bg-ink text-bg' : 'bg-surface hover:bg-surface-strong liquid:glass liquid:hover:bg-surface-strong'}`}
      >
        <Icon icon={icon} size={20} />
        {children}
      </button>
    </Tip>
  )
}

function RingerPicker({ value, onChange }: { value: Ringer; onChange: (mode: Ringer) => void }) {
  const id = useId()
  return (
    <div role="group" aria-label="Ringer" className="flex min-w-0 max-w-[260px] flex-1 gap-1 rounded-[18px] bg-surface p-1 liquid:glass">
      {RINGERS.map((ringer) => {
        const selected = ringer.value === value
        return (
          <Tip key={ringer.value} tip={ringer.label}>
            <button
              aria-label={ringer.label}
              aria-pressed={selected}
              onClick={() => onChange(ringer.value)}
              className={`relative grid h-9 min-w-9 flex-1 place-items-center rounded-[14px] transition-colors ${selected ? '' : 'text-ink/50 hover:text-ink'}`}
            >
              {selected ? <motion.span layoutId={`ringer-${id}`} className="absolute inset-0 rounded-[14px] bg-surface-strong liquid:bg-[var(--glass-rim)] liquid:shadow-[inset_0_0_0_0.5px_var(--glass-edge),0_1px_4px_-1px_var(--glass-shadow)]" transition={spring} /> : null}
              <Icon icon={ringer.icon} size={19} className="relative" />
            </button>
          </Tip>
        )
      })}
    </div>
  )
}

function PhoneControls() {
  const connected = useSnapshotPart((s) => !!s.phone?.connected)
  const phoneDevice = useSnapshotPart((s) => s.phone?.device)
  const phoneProfile = useSnapshotPart((s) => s.phone?.profile)
  const has = useHasFeature('device')
  const hasScreen = useHasFeature('screen')
  const hasProfiles = useHasFeature('profiles')
  const toast = useToast()
  const [ringing, setRinging] = useState(false)
  if (!connected) return null
  const fail = (error: unknown) => toast(error instanceof RequestError && error.code === 'denied' ? 'Allow this on the phone first' : 'The phone could not do that')
  const device = has ? phoneDevice : undefined
  const profile = hasProfiles && phoneProfile && phoneProfile.profiles.length > 1 ? phoneProfile : null
  return (
    <section>
      <GroupLabel>Phone</GroupLabel>
      <Group>
        {device || hasScreen ? (
          <div className="flex items-center gap-2 px-[18px] py-3">
            {device ? <RingerPicker value={device.ringer} onChange={(mode) => void request('ringer.set', { mode }).catch(fail)} /> : null}
            <div className="ml-auto flex items-center gap-2">
              {device ? (
                <>
                  <Tile icon={Moon02Icon} label="Do not disturb" tip="Do not disturb" on={device.dnd} onClick={() => void request('dnd.set', { on: !device.dnd }).catch(fail)} />
                  <Tile
                    icon={LocateIcon}
                    label={ringing ? 'Stop ringing' : 'Find my phone'}
                    tip={ringing ? 'Ringing loudly until you stop it or touch the phone' : 'Find my phone, rings even on silent'}
                    on={ringing}
                    onClick={() => {
                      const on = !ringing
                      setRinging(on)
                      void request('find.ring', { on }).catch((e) => {
                        setRinging(false)
                        fail(e)
                      })
                    }}
                  >
                    {ringing ? 'Stop' : null}
                  </Tile>
                </>
              ) : null}
              {hasScreen ? <Tile icon={SmartPhone01Icon} label="Show phone screen" tip="Show the phone screen here, the phone asks first" onClick={() => void calm.invoke('openMirror')} /> : null}
              <CameraTiles Tile={Tile} />
            </div>
          </div>
        ) : null}
        {profile ? (
          <div role="group" aria-label="Profile" className="flex items-center gap-3 px-[18px] py-3">
            <span aria-hidden className="shrink-0 text-ink/45">
              <Icon icon={UserSwitchIcon} size={19} />
            </span>
            <div className="min-w-0 flex-1">
              <Segmented
                options={profile.profiles.map((p) => ({ value: p.id, label: p.name }))}
                value={profile.id}
                onChange={(id) => void request('profile.set', { profileId: id }).catch(fail)}
              />
            </div>
          </div>
        ) : null}
      </Group>
    </section>
  )
}

function SendToPhone() {
  const toast = useToast()
  const files = useRef<HTMLInputElement>(null)
  const [text, setText] = useState('')
  const connected = useSnapshotPart((s) => !!s.phone?.connected)
  const phoneName = useSnapshotPart((s) => s.phone?.name ?? '')
  if (!connected) return null
  const send = async () => {
    if (!text.trim()) return
    const kind = await calm.invoke('sendText', text)
    toast(kind === 'link' ? 'Opened on the phone' : 'Copied on the phone')
    setText('')
  }
  return (
    <section>
      <GroupLabel>Send to phone</GroupLabel>
      <div className="flex flex-col gap-2.5">
        <PillField
          value={text}
          onChange={setText}
          onSubmit={() => void send()}
          placeholder="A link opens there, text is copied"
          trailing={<RoundButton icon={ArrowUp02Icon} label="Send" size={38} active={!!text.trim()} onClick={() => void send()} />}
        />
        <div className="flex items-center gap-2 px-1 text-[13px] text-ink/50">
          <Pill onClick={() => files.current?.click()}>
            <Icon icon={File01Icon} size={16} />
            Send files
          </Pill>
          <span>or drop them anywhere here</span>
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
        <Transfers />
      </div>
    </section>
  )
}

function Transfers() {
  const all = useSnapshotPart((s) => s.transfers)
  const transfers = all.slice(0, 5)
  const connected = useSnapshotPart((s) => !!s.phone?.connected)
  if (!transfers.length) return null
  return (
    <Group>
      <AnimatePresence initial={false}>
        {transfers.map((t) => (
          <motion.div key={t.id} initial={{ opacity: 0, height: 0 }} animate={{ opacity: 1, height: 'auto' }} transition={softSpring}>
            <Row
              title={t.name}
              sub={
                t.state === 'running'
                  ? `${t.direction === 'in' ? 'Receiving' : 'Sending'}, ${bytesLabel(t.done)} of ${bytesLabel(t.size)}`
                  : t.state === 'failed'
                    ? `Stopped, ${t.reason ?? 'the phone went away'}`
                    : `${t.direction === 'in' ? 'Saved in Downloads' : 'Sent'}, ${bytesLabel(t.size)}`
              }
              trailing={
                t.state === 'running' ? (
                  <div className="h-1 w-20 overflow-hidden rounded-full bg-ink/10">
                    <motion.div className="h-full bg-ink/75" animate={{ width: `${t.size ? (t.done / t.size) * 100 : 0}%` }} transition={softSpring} />
                  </div>
                ) : t.state === 'done' && t.direction === 'in' && t.path ? (
                  <Pill onClick={() => void calm.invoke('openDownload', t.path!)}>Show in folder</Pill>
                ) : t.state === 'failed' && t.direction === 'out' && connected ? (
                  <Pill onClick={() => void calm.invoke('retryTransfer', t.id)}>Try again</Pill>
                ) : null
              }
            />
          </motion.div>
        ))}
      </AnimatePresence>
    </Group>
  )
}
