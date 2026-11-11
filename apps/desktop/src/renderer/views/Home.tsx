import {
  ArrowUp02Icon,
  Copy01Icon,
  File01Icon,
  Location01Icon,
  NextIcon,
  PauseIcon,
  PlayIcon,
  PreviousIcon,
  SmartPhone01Icon,
  VolumeHighIcon,
  VolumeLowIcon,
} from '@hugeicons/core-free-icons'
import { AnimatePresence, motion } from 'motion/react'
import { useRef, useState } from 'react'
import type { MediaAction, Ringer } from '../../shared/protocol'
import { calm, request, RequestError, useHasFeature, useNow, useSnapshot } from '../lib/calm'
import { bytesLabel, pathLabel } from '../lib/format'
import { useNavigate } from '../lib/nav'
import { Empty, Group, GroupLabel, Icon, Page, PhoneImage, Pill, PillField, RoundButton, Row, Segmented, SolidButton, softSpring, Switch, useToast } from '../ui/kit'

export function Home() {
  const snap = useSnapshot()
  const navigate = useNavigate()
  const phone = snap.phone
  if (!phone) {
    return (
      <Page title="CalmOS">
        <Empty
          title="Your phone, calmly, on this computer"
          body="Notifications, codes, texts, files and deep mode on both screens. Pair your phone from Settings to start."
          action={<SolidButton onClick={() => navigate('settings')}>Pair your phone</SolidButton>}
        />
      </Page>
    )
  }
  return (
    <Page title="Essentials" wide>
      {!phone.connected ? <Away /> : null}
      <div className="grid gap-x-6 lg:grid-cols-2">
        <div>
          <DeepMode />
          <Otp />
          <LiveUpdates />
          <NowPlaying />
        </div>
        <div>
          <PhoneControls />
          <SendToPhone />
        </div>
      </div>
    </Page>
  )
}

function Away() {
  const snap = useSnapshot()
  const summary = snap.phones.find((p) => p.id === snap.phone?.id)
  const ago = summary?.lastSeen ? new Date(summary.lastSeen).toLocaleString([], { weekday: 'short', hour: 'numeric', minute: '2-digit' }) : null
  return (
    <div className="rounded-[20px] bg-ink/[0.07] px-5 py-4 text-[14px] leading-relaxed">
      {snap.phone?.name} is away{ago ? `, last seen ${ago}` : ''}. Tasks and notes below are the last copy; they update when the phone is back.
    </div>
  )
}

const LENGTHS = [
  { value: '25', label: '25 min' },
  { value: '50', label: '50 min' },
  { value: '90', label: '90 min' },
] as const

function DeepMode() {
  const phone = useSnapshot().phone
  const has = useHasFeature('deep')
  const toast = useToast()
  const now = useNow(1000)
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
    const leftMs = deep.endsAt ? Math.max(0, deep.endsAt - now) : 0
    const minutes = Math.floor(leftMs / 60_000)
    const seconds = Math.floor((leftMs % 60_000) / 1000)
    return (
      <section>
        <GroupLabel>Deep mode</GroupLabel>
        <motion.div layout className="rounded-[20px] bg-ink/[0.07] px-5 pb-5 pt-4">
          <div className="display text-[26px] leading-snug">{deep.goal || 'Focus'}</div>
          {deep.endsAt ? (
            <div className="mt-1 font-mono text-[40px] font-light tabular-nums tracking-tight">
              {minutes}:{String(seconds).padStart(2, '0')}
            </div>
          ) : null}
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
      <motion.div layout className="flex flex-col gap-3 rounded-[20px] bg-ink/[0.07] p-4">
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

function Otp() {
  const otp = useSnapshot().phone?.otp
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
  const items = useSnapshot().phone?.liveUpdates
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
  const media = useSnapshot().phone?.media
  const has = useHasFeature('media')
  const toast = useToast()
  if (!has || !media) return null
  const control = (action: MediaAction) =>
    void request('media.control', { action }).catch(() => toast('The phone did not respond'))
  return (
    <section>
      <GroupLabel>Now playing</GroupLabel>
      <motion.div layout className="flex items-center gap-4 rounded-[20px] bg-ink/[0.07] p-3 pr-4">
        {media.art ? (
          <img src={`data:image/jpeg;base64,${media.art}`} className="h-16 w-16 shrink-0 rounded-[14px] object-cover" alt="" />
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

const RINGERS: { value: Ringer; label: string }[] = [
  { value: 'normal', label: 'Ring' },
  { value: 'vibrate', label: 'Vibrate' },
  { value: 'silent', label: 'Silent' },
]

function PhoneControls() {
  const snap = useSnapshot()
  const phone = snap.phone
  const has = useHasFeature('device')
  const hasScreen = useHasFeature('screen')
  const hasProfiles = useHasFeature('profiles')
  const toast = useToast()
  const [ringing, setRinging] = useState(false)
  if (!phone?.connected) return null
  const fail = (error: unknown) => toast(error instanceof RequestError && error.code === 'denied' ? 'Allow this on the phone first' : 'The phone could not do that')
  const device = phone.device
  return (
    <section>
      <GroupLabel>Phone</GroupLabel>
      <Group>
        {has && device ? (
          <>
            <Row title="Battery" trailing={<span className="text-ink/60">{device.battery}%{device.charging ? ', charging' : ''}</span>} />
            <div className="px-[18px] py-3">
              <Segmented
                options={RINGERS}
                value={device.ringer}
                onChange={(mode) => void request('ringer.set', { mode }).catch(fail)}
              />
            </div>
            <Row title="Do not disturb" trailing={<Switch label="Do not disturb" checked={device.dnd} onChange={(on) => void request('dnd.set', { on }).catch(fail)} />} />
            <Row
              title="Find my phone"
              sub={ringing ? 'Ringing loudly until you stop it or touch the phone' : 'Rings even on silent'}
              trailing={
                <Pill
                  active={ringing}
                  onClick={() => {
                    const on = !ringing
                    setRinging(on)
                    void request('find.ring', { on }).catch((e) => {
                      setRinging(false)
                      fail(e)
                    })
                  }}
                >
                  <Icon icon={Location01Icon} size={16} />
                  {ringing ? 'Stop' : 'Ring'}
                </Pill>
              }
            />
          </>
        ) : null}
        {hasProfiles && phone.profile && phone.profile.profiles.length > 1 ? (
          <div className="px-[18px] py-3">
            <div className="pb-2 text-[13px] text-ink/50">Profile</div>
            <Segmented
              options={phone.profile.profiles.map((p) => ({ value: p.id, label: p.name }))}
              value={phone.profile.id}
              onChange={(id) => void request('profile.set', { profileId: id }).catch(fail)}
            />
          </div>
        ) : null}
        {hasScreen ? (
          <Row
            title="Phone screen"
            sub="Watch it here. The phone asks first."
            trailing={
              <Pill onClick={() => void calm.invoke('openMirror')}>
                <Icon icon={SmartPhone01Icon} size={16} />
                Show
              </Pill>
            }
          />
        ) : null}
        <Row title="Connection" trailing={<span className="text-ink/60">{pathLabel(phone.path)}</span>} />
      </Group>
    </section>
  )
}

function SendToPhone() {
  const snap = useSnapshot()
  const toast = useToast()
  const files = useRef<HTMLInputElement>(null)
  const [text, setText] = useState('')
  const phone = snap.phone
  if (!phone?.connected) return null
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
              if (paths.length) void calm.invoke('sendFiles', paths)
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
  const transfers = useSnapshot().transfers.slice(0, 5)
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
                    ? 'Stopped'
                    : `${t.direction === 'in' ? 'Saved in Downloads' : 'Sent'}, ${bytesLabel(t.size)}`
              }
              onClick={t.path && t.direction === 'in' && t.state === 'done' ? () => void calm.invoke('openDownload', t.path!) : undefined}
              trailing={
                t.state === 'running' ? (
                  <div className="h-1 w-20 overflow-hidden rounded-full bg-ink/10">
                    <motion.div className="h-full bg-ink/75" animate={{ width: `${t.size ? (t.done / t.size) * 100 : 0}%` }} transition={softSpring} />
                  </div>
                ) : null
              }
            />
          </motion.div>
        ))}
      </AnimatePresence>
    </Group>
  )
}
