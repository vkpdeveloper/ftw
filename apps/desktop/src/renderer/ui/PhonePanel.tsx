import { ArrowDown01Icon, LocateIcon, SmartPhone01Icon, StopIcon, Tick02Icon } from '@hugeicons/core-free-icons'
import { AnimatePresence, motion } from 'motion/react'
import { useEffect, useRef, useState } from 'react'
import { batteryLine, routeLong, SLOWER_ROUTE_TIP } from '../../shared/home'
import { phoneChoices } from '../../shared/pairing'
import type { Ringer } from '../../shared/protocol'
import { calm, request, useHasFeature, useNow, useSnapshotPart } from '../lib/calm'
import { usePhoneFail } from '../lib/fail'
import { awayLine } from '../lib/format'
import { Icon, Segmented, spring, Switch } from './kit'

const RINGERS: { value: Ringer; label: string }[] = [
  { value: 'normal', label: 'Ring' },
  { value: 'vibrate', label: 'Vibrate' },
  { value: 'silent', label: 'Silent' },
]

const ROW = 'flex h-9 w-full items-center gap-2.5 rounded-[10px] px-3 text-left outline-none hover:bg-ink/[0.09] focus-visible:bg-ink/[0.09]'

/**
 * The phone in the title bar, as a button: it opens a small panel with the
 * battery and route, the ringer, Do not disturb, Show phone screen and Find
 * phone, and with several phones paired, which one CalmOS acts on.
 */
export function PhonePill({ text, connected }: { text: string; connected: boolean }) {
  const [open, setOpen] = useState(false)
  const box = useRef<HTMLDivElement>(null)
  const button = useRef<HTMLButtonElement>(null)
  // Kept here, not in the panel: the phone rings on after the panel closes, so Stop ringing stays.
  const [ringing, setRinging] = useState(false)
  const phoneId = useSnapshotPart((s) => s.phone?.id ?? null)
  useEffect(() => setRinging(false), [connected, phoneId])
  useEffect(() => {
    if (!open) return
    const outside = (event: PointerEvent) => {
      if (!box.current?.contains(event.target as Node)) setOpen(false)
    }
    const escape = (event: KeyboardEvent) => {
      if (event.key !== 'Escape') return
      setOpen(false)
      button.current?.focus()
    }
    document.addEventListener('pointerdown', outside)
    document.addEventListener('keydown', escape)
    return () => {
      document.removeEventListener('pointerdown', outside)
      document.removeEventListener('keydown', escape)
    }
  }, [open])
  return (
    <div ref={box} className="no-drag relative min-w-0">
      <button
        ref={button}
        aria-haspopup="dialog"
        aria-expanded={open}
        onClick={() => setOpen((was) => !was)}
        className="flex min-w-0 shrink-0 items-center gap-2 rounded-full transition-colors hover:text-ink liquid:glass liquid:py-1.5 liquid:pl-2.5 liquid:pr-3 liquid:text-ink/70"
      >
        <span className={`h-1.5 w-1.5 shrink-0 rounded-full ${connected ? 'bg-ink' : 'bg-ink/30'}`} />
        <span className="truncate">{text}</span>
        <Icon icon={ArrowDown01Icon} size={12} className="shrink-0 opacity-60" />
      </button>
      <AnimatePresence>{open ? <Panel ringing={ringing} setRinging={setRinging} onDone={() => setOpen(false)} /> : null}</AnimatePresence>
    </div>
  )
}

function Panel({ ringing, setRinging, onDone }: { ringing: boolean; setRinging: (on: boolean) => void; onDone: () => void }) {
  const panel = useRef<HTMLDivElement>(null)
  const fail = usePhoneFail()
  const now = useNow(1000)
  const name = useSnapshotPart((s) => s.phone?.name ?? 'The phone')
  const connected = useSnapshotPart((s) => !!s.phone?.connected)
  const path = useSnapshotPart((s) => s.phone?.path ?? null)
  const relayed = useSnapshotPart((s) => !!s.phone?.relayed)
  const device = useSnapshotPart((s) => (s.phone?.connected ? s.phone.device : null))
  const away = useSnapshotPart((s) => s.phones.find((p) => p.id === s.phone?.id) ?? null)
  const phones = useSnapshotPart((s) => s.phones)
  const current = useSnapshotPart((s) => s.phone?.id ?? null)
  const choices = phoneChoices(phones, current)
  const canShow = useHasFeature('screen')
  const canFind = useHasFeature('device')
  // The first control takes focus, so the keyboard lands in the panel.
  useEffect(() => {
    panel.current?.querySelector<HTMLElement>('button')?.focus()
  }, [])
  return (
    <motion.div
      ref={panel}
      role="dialog"
      aria-label={name}
      initial={{ opacity: 0, scale: 0.96 }}
      animate={{ opacity: 1, scale: 1 }}
      exit={{ opacity: 0, transition: { duration: 0.08 } }}
      transition={spring}
      style={{ transformOrigin: 'top right' }}
      className="absolute right-0 top-full z-50 mt-2 flex w-[300px] flex-col gap-1 rounded-[16px] p-1.5 text-[13.5px] text-ink [background:color-mix(in_srgb,var(--ink)_9%,var(--bg))] shadow-[0_0_0_1px_color-mix(in_srgb,var(--ink)_8%,transparent),0_14px_40px_rgb(0_0_0/0.4)] liquid:glass-panel"
    >
      {choices.length ? (
        <div role="radiogroup" aria-label="Phone in use" className="flex flex-col border-b border-ink/[0.08] pb-1">
          {choices.map((choice) => (
            <button
              key={choice.id}
              role="radio"
              aria-checked={choice.checked}
              onClick={() => {
                if (!choice.checked) void calm.invoke('setSettings', { phoneChoice: choice.id })
              }}
              className={ROW}
            >
              <span className="min-w-0 flex-1 truncate">{choice.label}</span>
              {choice.checked ? <Icon icon={Tick02Icon} size={15} className="shrink-0 text-ink/70" /> : <span className="shrink-0 text-[12.5px] text-muted">Use this phone</span>}
            </button>
          ))}
        </div>
      ) : null}
      <div className="px-3 pb-1 pt-2">
        <div className="truncate text-[15px] font-medium">{name}</div>
        {connected ? (
          <>
            <div className="truncate text-[12.5px] text-muted" title={relayed && path === 'tailscale' ? SLOWER_ROUTE_TIP : undefined}>
              {routeLong(path, relayed)}
            </div>
            {device ? <div className="text-[12.5px] text-muted">{batteryLine(device)}</div> : null}
          </>
        ) : (
          <div className="text-[12.5px] text-muted">{awayLine(name, away?.lastSeen ?? null, away?.nextTry ?? null, now)}</div>
        )}
      </div>
      {device ? (
        <div className="flex flex-col gap-2 px-1.5 pb-1">
          <Segmented label="Ringer" options={RINGERS} value={device.ringer} onChange={(mode) => void request('ringer.set', { mode }).catch(fail)} />
          <div className="flex items-center gap-3 px-1.5">
            <span className="min-w-0 flex-1">Do not disturb</span>
            <Switch label="Do not disturb" checked={device.dnd} onChange={(on) => void request('dnd.set', { on }).catch(fail)} />
          </div>
        </div>
      ) : null}
      {canShow || canFind ? (
        <div className="flex flex-col border-t border-ink/[0.08] pt-1">
          {canShow ? (
            <button
              onClick={() => {
                void calm.invoke('openMirror')
                onDone()
              }}
              className={ROW}
            >
              <Icon icon={SmartPhone01Icon} size={16} className="shrink-0 text-ink/70" />
              <span className="min-w-0 flex-1 truncate">Show phone screen</span>
            </button>
          ) : null}
          {canFind ? (
            <button
              onClick={() => {
                const on = !ringing
                setRinging(on)
                void request('find.ring', { on }).catch((e: unknown) => {
                  setRinging(false)
                  fail(e)
                })
              }}
              className={ROW}
            >
              <Icon icon={ringing ? StopIcon : LocateIcon} size={16} className="shrink-0 text-ink/70" />
              <span className="min-w-0 flex-1 truncate">{ringing ? 'Stop ringing' : 'Find phone'}</span>
            </button>
          ) : null}
        </div>
      ) : null}
    </motion.div>
  )
}
