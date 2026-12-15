import { CheckmarkCircle02Icon, Refresh01Icon } from '@hugeicons/core-free-icons'
import { AnimatePresence, motion } from 'motion/react'
import { useEffect, useMemo, useRef, useState, type ReactNode } from 'react'
import type { Candidate, Pairing } from '../../shared/bridge'
import { PAIRING_REFRESH_MS, pairChecklist, pairHelpDue } from '../../shared/pairing'
import { qrMatrix, qrPath } from '../../shared/qr'
import { SHORTCUT_LABELS } from '../../shared/shortcuts'
import { calm, useNow, useSnapshotPart } from '../lib/calm'
import { routesLabel } from '../lib/format'
import { GhostButton, Group, Icon, Keys, Page, Pill, PillField, Rise, Row, Sheet, softSpring, SolidButton, Switch, useToast } from '../ui/kit'

/*
 * Pairing a phone, in two places with the same parts: full page on Home
 * while no phone is paired (FirstRun), and the Add a phone sheet in Settings
 * for another one. After either, "You're set" offers the useful defaults.
 */

/** Where Pair a computer is in the phone app, as the phone names it. */
const ON_THE_PHONE = 'On your phone, in CalmOS: tap the round button in the dock, pick Settings, then Computers > Pair a computer.'

/** Found phones kept fresh, and a pairing QR code while nothing is pairing, for as long as [active]. */
function usePairingLive(active: boolean) {
  const [refreshing, setRefreshing] = useState(false)
  const busy = useSnapshotPart((s) => s.pairing !== null)
  const [qrText, setQrText] = useState<string | null>(null)
  useEffect(() => {
    if (!active) return
    const refresh = () => {
      setRefreshing(true)
      void calm.invoke('refreshCandidates').finally(() => setRefreshing(false))
    }
    refresh()
    // Each look may sweep the Wi-Fi (hundreds of addresses) and read the tailnet: no more often than this.
    const timer = setInterval(refresh, PAIRING_REFRESH_MS)
    return () => clearInterval(timer)
  }, [active])
  useEffect(() => {
    if (!active || busy) return
    // A fresh code on open, after a pairing ends, when the window shows again and before the main process lets one lapse (2 minutes).
    let live = true
    const start = () => void calm.invoke('qrStart').then((uri) => live && setQrText(uri))
    const onVisibility = () => (document.hidden ? void calm.invoke('qrStop') : start())
    start()
    const timer = setInterval(start, 100_000)
    document.addEventListener('visibilitychange', onVisibility)
    return () => {
      live = false
      clearInterval(timer)
      document.removeEventListener('visibilitychange', onVisibility)
      setQrText(null)
      void calm.invoke('qrStop')
    }
  }, [active, busy])
  return { refreshing, qrText }
}

/** The pairing this page shows: one the phone asked for is asked about over every page instead ([PairAsked]). */
const pairingHere = (pairing: Pairing | null) => (pairing?.asked ? null : pairing)

/** The Add a phone sheet in Settings, for a second phone. */
export function AddPhoneSheet({ open, onClose }: { open: boolean; onClose: () => void }) {
  const pairing = useSnapshotPart((s) => pairingHere(s.pairing))
  const { refreshing, qrText } = usePairingLive(open)
  // Paired: the sheet makes way for "You're set".
  useEffect(() => {
    if (open && pairing?.stage === 'done') onClose()
  }, [open, pairing?.stage, onClose])
  const close = () => {
    if (pairing && pairing.stage !== 'done') void calm.invoke('pairCancel')
    onClose()
  }
  return (
    <Sheet open={open} onClose={close} title={pairing ? stageTitle(pairing) : 'Add a phone'}>
      <AnimatePresence mode="wait" initial={false}>
        {pairing ? (
          <motion.div key={pairing.stage} initial={{ opacity: 0, y: 8 }} animate={{ opacity: 1, y: 0 }} exit={{ opacity: 0 }} transition={softSpring} className="px-1">
            <PairStage pairing={pairing} onCancel={close} />
          </motion.div>
        ) : (
          <motion.div key="list" initial={{ opacity: 0 }} animate={{ opacity: 1 }} exit={{ opacity: 0 }}>
            <div className="px-1 pb-3 text-[14px] leading-relaxed text-ink/60">{ON_THE_PHONE}</div>
            <FoundPhones refreshing={refreshing} />
            {qrText ? (
              <div className="flex justify-center pt-5">
                <PairQr text={qrText} />
              </div>
            ) : null}
            <GetTheApp />
          </motion.div>
        )}
      </AnimatePresence>
    </Sheet>
  )
}

/** Home with no phone paired: the three steps on the page itself. */
export function FirstRun() {
  const pairing = useSnapshotPart((s) => pairingHere(s.pairing))
  const keysAvailable = useSnapshotPart((s) => s.keysAvailable)
  const keysNote = useSnapshotPart((s) => s.notes.keys)
  const { refreshing, qrText } = usePairingLive(keysAvailable)
  if (!keysAvailable) {
    return (
      <Page title="Pair your phone">
        <Group>
          <Row title="Pairing is off" sub={<span className="block whitespace-normal">{keysNote ?? 'There is no safe place to keep the pairing key.'}</span>} dim />
        </Group>
      </Page>
    )
  }
  const working = pairing !== null && pairing.stage !== 'done'
  return (
    <Page title="Pair your phone" wide>
      <div className="pb-2 text-[14.5px] leading-relaxed text-ink/60">Your phone, calmly, on this computer: notifications, codes, files and deep mode on both screens.</div>
      <Step n={1} title="Open CalmOS on your phone">
        <div className="text-[14px] leading-relaxed text-ink/60">{ON_THE_PHONE}</div>
      </Step>
      <Step n={2} title="Pick your phone here, or scan the code" dim={working}>
        {working ? (
          <div className="text-[14px] text-ink/60">{`Pairing with ${pairing.name}`}</div>
        ) : (
          <div className="flex flex-wrap items-start gap-6">
            <div className="min-w-[280px] flex-1">
              <FoundPhones refreshing={refreshing} />
            </div>
            <div className="w-[220px] shrink-0 pt-2.5">{qrText ? <PairQr text={qrText} /> : null}</div>
          </div>
        )}
      </Step>
      <Step n={3} title="Check the code">
        {working ? (
          <AnimatePresence mode="wait" initial={false}>
            <motion.div key={pairing.stage} initial={{ opacity: 0, y: 8 }} animate={{ opacity: 1, y: 0 }} exit={{ opacity: 0 }} transition={softSpring}>
              {pairing.stage === 'confirm' ? <div className="pb-1 text-[17px]">{stageTitle(pairing)}</div> : null}
              <PairStage pairing={pairing} onCancel={() => void calm.invoke('pairCancel')} />
            </motion.div>
          </AnimatePresence>
        ) : (
          <div className="text-[14px] leading-relaxed text-ink/60">Both screens show the same six digits. Pair only if they match.</div>
        )}
      </Step>
      <GetTheApp />
    </Page>
  )
}

function Step({ n, title, dim = false, children }: { n: number; title: string; dim?: boolean; children: ReactNode }) {
  return (
    <section className={`flex gap-4 pt-6 transition-opacity ${dim ? 'opacity-60' : ''}`}>
      <div className="grid h-7 w-7 shrink-0 place-items-center rounded-full bg-ink/[0.09] text-[13.5px] tabular-nums text-ink/70">{n}</div>
      <div className="min-w-0 flex-1">
        <div className="pb-1.5 pt-0.5 text-[17px]">{title}</div>
        {children}
      </div>
    </section>
  )
}

const stageTitle = (pairing: Pairing) => (pairing.stage === 'confirm' ? `Pair with ${pairing.name}?` : pairing.name)

/** Where a pairing stands: connecting, the code, the QR confirm, done or failed. */
function PairStage({ pairing, onCancel }: { pairing: Pairing; onCancel: () => void }) {
  if (pairing.stage === 'connecting') return <div className="py-6 text-[15px] text-ink/60">Connecting</div>
  if (pairing.stage === 'done') return <div className="py-6 text-[17px]">Paired</div>
  if (pairing.stage === 'code' || pairing.stage === 'confirm') {
    return (
      <div className="flex flex-col gap-4 py-2">
        <div>
          <div className="selectable font-mono text-[48px] font-light tracking-[0.2em] tabular-nums">
            {pairing.code.slice(0, 3)} {pairing.code.slice(3)}
          </div>
          <OpenFor until={pairing.until} />
        </div>
        {pairing.stage === 'code' ? (
          <>
            <div className="text-[14.5px] leading-relaxed text-ink/60">Tap Pair on the phone if it shows the same code.</div>
            <div>
              <GhostButton onClick={onCancel}>Cancel</GhostButton>
            </div>
          </>
        ) : (
          <>
            <div className="text-[14.5px] leading-relaxed text-ink/60">
              {pairing.asked ? 'Pair only if you asked on your phone and it shows the same code.' : "This phone scanned the code. Pair only if it's yours and it shows the same code."}
            </div>
            <div className="flex gap-2">
              <SolidButton onClick={() => void calm.invoke('qrConfirm')}>Pair</SolidButton>
              <GhostButton onClick={onCancel}>Cancel</GhostButton>
            </div>
          </>
        )}
      </div>
    )
  }
  const retry = pairing.retry
  return (
    <div className="flex flex-col gap-4 py-2">
      <div>
        <div className="text-[15px] leading-relaxed">{pairing.message}</div>
        {pairing.waiting ? <div className="pt-1 text-[13.5px] leading-relaxed text-ink/50">CalmOS tries again by itself as soon as it opens…</div> : null}
      </div>
      <div className="flex gap-2">
        {retry ? <SolidButton onClick={() => void calm.invoke('pair', retry)}>Try again</SolidButton> : null}
        <GhostButton onClick={() => void calm.invoke('pairCancel')}>{pairing.asked ? 'Close' : 'Back to the list'}</GhostButton>
      </div>
    </div>
  )
}

/** Phones found nearby, a way to type an address, and after a while with nothing found, what to check. */
function FoundPhones({ refreshing }: { refreshing: boolean }) {
  const allCandidates = useSnapshotPart((s) => s.candidates)
  const candidates = allCandidates.filter((c) => !c.paired)
  const [since] = useState(() => Date.now())
  const now = useNow(1000)
  const help = pairHelpDue(since, now, candidates.length)
  return (
    <>
      <div className="overflow-hidden rounded-[20px] bg-ink/[0.07] liquid:bg-surface liquid:glass-rim [&>*+*]:border-t [&>*+*]:border-ink/[0.07]">
        {/* Rows answer to their own presence: one that comes or goes while the sheet swaps to a pairing would otherwise hold the swap forever. */}
        <AnimatePresence>
          {candidates.map((c, i) => (
            <Rise key={c.key} index={i}>
              <CandidateRow candidate={c} />
            </Rise>
          ))}
        </AnimatePresence>
        <Row
          title={<span className="text-ink/50">{candidates.length ? 'Looking for more' : 'Looking for phones'}</span>}
          trailing={
            <motion.span animate={{ rotate: refreshing ? 180 : 0 }} transition={softSpring} className="grid text-muted">
              <Icon icon={Refresh01Icon} size={16} />
            </motion.span>
          }
        />
        <TypedAddress />
      </div>
      <AnimatePresence initial={false}>{help ? <NotFinding key="help" /> : null}</AnimatePresence>
    </>
  )
}

/** After 20 seconds with no phone found: what usually stops it, and on a Mac the page that allows it. */
function NotFinding() {
  const os = useSnapshotPart((s) => s.os)
  const usb = useSnapshotPart((s) => s.notes.usb)
  const checks = pairChecklist(os, usb)
  return (
    <motion.div initial={{ opacity: 0, y: 6 }} animate={{ opacity: 1, y: 0 }} exit={{ opacity: 0 }} transition={softSpring}>
      <Group label="Not finding your phone? Check these">
        {checks.map((check) => (
          <Row
            key={check.title}
            leading={<Icon icon={CheckmarkCircle02Icon} size={18} className="shrink-0 text-muted" />}
            title={<span className="block whitespace-normal">{check.title}</span>}
            sub={check.sub ? <span className="block whitespace-normal">{check.sub}</span> : undefined}
            trailing={check.action === 'localNetwork' ? <Pill onClick={() => void calm.invoke('openLocalNetworkSettings')}>Open</Pill> : undefined}
          />
        ))}
      </Group>
    </motion.div>
  )
}

/** The pairing link as a QR code, dark on white so a phone reads it in dark mode too. */
function PairQr({ text }: { text: string }) {
  const { size, d } = useMemo(() => qrPath(qrMatrix(text)), [text])
  return (
    <div className="flex max-w-[220px] flex-col items-center gap-3">
      <svg viewBox={`0 0 ${size} ${size}`} width={180} height={180} shapeRendering="crispEdges" className="rounded-[14px]" role="img" aria-label="Pairing QR code">
        <rect width={size} height={size} fill="#fff" />
        <path d={d} fill="#000" />
      </svg>
      <div className="text-center text-[13.5px] leading-relaxed text-ink/60">Or in the same place, tap Scan QR code and point it here.</div>
    </div>
  )
}

/** For someone who has not put CalmOS on the phone yet. */
function GetTheApp() {
  return (
    <div className="px-1 pt-6 text-[13.5px] leading-relaxed text-ink/50">
      Don't have CalmOS on your phone yet? Get it at{' '}
      <button onClick={() => void calm.invoke('openExternal', 'https://calmos.app')} className="text-ink/80 underline underline-offset-2 hover:text-ink">
        calmos.app
      </button>
    </div>
  )
}

/** "Open for 1:42": the phone's pairing window, counting down under the code. */
function OpenFor({ until }: { until: number }) {
  const now = useNow(1000)
  const left = Math.max(0, Math.ceil((until - now) / 1000))
  return <div className="pt-1 text-[13.5px] tabular-nums text-ink/50">{`Open for ${Math.floor(left / 60)}:${String(left % 60).padStart(2, '0')}`}</div>
}

/** For a phone discovery does not see: its Wi-Fi or Tailscale address, typed in. */
function TypedAddress() {
  const toast = useToast()
  const [open, setOpen] = useState(false)
  const [text, setText] = useState('')
  const pair = async () => {
    if (!text.trim()) return
    if (!(await calm.invoke('pair', `addr:${text.trim()}`))) toast('That is not an address')
  }
  if (!open) return <Row title="Not here? Type its address" onClick={() => setOpen(true)} />
  return (
    <div className="p-2.5">
      <PillField
        value={text}
        onChange={setText}
        onSubmit={() => void pair()}
        autoFocus
        placeholder="192.168.1.20 or pixel.tailnet.ts.net"
        trailing={<SolidButton disabled={!text.trim()} onClick={() => void pair()}>Pair</SolidButton>}
      />
    </div>
  )
}

function CandidateRow({ candidate }: { candidate: Candidate }) {
  return (
    <Row
      title={candidate.name}
      sub={routesLabel(candidate.path, candidate.routes)}
      onClick={() => void calm.invoke('pair', candidate.key)}
      trailing={<span className="text-[13.5px] text-ink/60">Pair</span>}
    />
  )
}

/**
 * A phone asked to pair, over the relay: asked here over whatever page is
 * open, with the code both screens show. Paired, it makes way for "You're set".
 */
export function PairAsked() {
  const asked = useSnapshotPart((s) => (s.pairing?.asked && s.pairing.stage !== 'done' ? s.pairing : null))
  // Kept while the sheet slides away.
  const [shown, setShown] = useState(asked)
  useEffect(() => {
    if (asked) setShown(asked)
  }, [asked])
  const cancel = () => void calm.invoke('pairCancel')
  return (
    <Sheet open={asked !== null} onClose={cancel} title={shown ? stageTitle(shown) : undefined}>
      {shown ? (
        <div className="px-1">
          <PairStage pairing={shown} onCancel={cancel} />
        </div>
      ) : null}
    </Sheet>
  )
}

/**
 * "You're set": once a phone pairs, the defaults worth choosing now, and the
 * two shortcuts worth knowing. Open at login is offered on; what the switches
 * show is kept when the card closes.
 */
export function YoureSet() {
  const paired = useSnapshotPart((s) => (s.pairing?.stage === 'done' ? s.pairing.name : null))
  const [phone, setPhone] = useState<string | null>(null)
  useEffect(() => {
    if (paired) setPhone(paired)
  }, [paired])
  return <YoureSetSheet phone={phone} onClose={() => setPhone(null)} />
}

function YoureSetSheet({ phone, onClose }: { phone: string | null; onClose: () => void }) {
  const settings = useSnapshotPart((s) => s.settings)
  const ask = useSnapshotPart((s) => s.shortcuts.ask.accelerator)
  const showScreen = useSnapshotPart((s) => s.shortcuts.showScreen.accelerator)
  const [choice, setChoice] = useState({ startAtLogin: true, clipboardSync: true, notifHistory: true })
  // Each time the card opens: login offered on, the other two as they are now.
  const shownFor = useRef<string | null>(null)
  useEffect(() => {
    if (!phone || shownFor.current === phone) return
    shownFor.current = phone
    setChoice({ startAtLogin: true, clipboardSync: settings.clipboardSync, notifHistory: settings.notifHistory !== false })
  }, [phone])
  const done = () => {
    const patch: Partial<typeof choice> = {}
    if (choice.startAtLogin !== settings.startAtLogin) patch.startAtLogin = choice.startAtLogin
    if (choice.clipboardSync !== settings.clipboardSync) patch.clipboardSync = choice.clipboardSync
    if (choice.notifHistory !== (settings.notifHistory !== false)) patch.notifHistory = choice.notifHistory
    if (Object.keys(patch).length) void calm.invoke('setSettings', patch)
    shownFor.current = null
    onClose()
  }
  const toggle = (key: keyof typeof choice) => (on: boolean) => setChoice((was) => ({ ...was, [key]: on }))
  const shortcuts = [
    { label: SHORTCUT_LABELS.ask, accelerator: ask },
    { label: SHORTCUT_LABELS.showScreen, accelerator: showScreen },
  ].filter((s) => s.accelerator)
  return (
    <Sheet open={phone !== null} onClose={done} title="You're set">
      <div className="px-1 text-[14px] leading-relaxed text-ink/60">{`${phone ?? 'Your phone'} is paired with this computer.`}</div>
      <Group>
        <Row
          title="Open CalmOS when you log in"
          sub="So your phone is here after a restart"
          trailing={<Switch label="Open CalmOS when you log in" checked={choice.startAtLogin} onChange={toggle('startAtLogin')} />}
        />
        <Row
          title={`Share clipboard with ${phone ?? 'your phone'}`}
          sub="Copy on one, paste on the other"
          trailing={<Switch label="Share clipboard" checked={choice.clipboardSync} onChange={toggle('clipboardSync')} />}
        />
        <Row
          title="Keep notification history on this computer"
          sub="To search later, kept on this computer only"
          trailing={<Switch label="Keep notification history on this computer" checked={choice.notifHistory} onChange={toggle('notifHistory')} />}
        />
      </Group>
      {shortcuts.length ? (
        <Group label="Shortcuts">
          {shortcuts.map((s) => (
            <Row key={s.label} title={s.label} trailing={<Keys accelerator={s.accelerator} />} />
          ))}
        </Group>
      ) : null}
      <div className="flex justify-end px-1 pt-5">
        <SolidButton onClick={done}>Done</SolidButton>
      </div>
    </Sheet>
  )
}
