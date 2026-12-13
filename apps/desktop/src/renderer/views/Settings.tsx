import { Add01Icon, ArrowRight01Icon, Cancel01Icon, Copy01Icon, Refresh01Icon } from '@hugeicons/core-free-icons'
import { useHotkeyRecorder } from '@tanstack/react-hotkeys'
import { AnimatePresence, motion } from 'motion/react'
import { useEffect, useMemo, useState } from 'react'
import type { CallAudioStatus, Candidate } from '../../shared/bridge'
import { SHORTCUT_IDS, SHORTCUT_LABELS, type ShortcutId, type ShortcutState } from '../../shared/shortcuts'
import type { HistoryKeepDays, HistoryStats } from '../../shared/history'
import { qrMatrix, qrPath } from '../../shared/qr'
import { calm, timeAgo, useNow, usePush, useSnapshotPart } from '../lib/calm'
import { bytesLabel, pathLabel, routesLabel } from '../lib/format'
import { acceleratorFromHotkey } from '../lib/shortcut'
import { GhostButton, Group, Icon, Keys, Page, Pill, PillField, RoundButton, Rise, Row, Segmented, Sheet, softSpring, SolidButton, Switch, useToast } from '../ui/kit'
import { PhoneControl } from './PhoneControl'

let addOnOpen = false
/** The next time Settings opens, it opens on the Add a phone sheet. */
export function openAddPhoneNext() {
  addOnOpen = true
}

export function Settings() {
  // Each section reads only its own part of the snapshot, so a transfer's progress renders none of them.
  const pairing = useSnapshotPart((s) => s.pairing)
  const version = useSnapshotPart((s) => s.version)
  const fingerprint = useSnapshotPart((s) => s.fingerprint)
  const desktopName = useSnapshotPart((s) => s.desktopName)
  const [adding, setAdding] = useState(() => {
    const add = addOnOpen
    addOnOpen = false
    return add
  })
  // A pairing that finishes or starts elsewhere (tray, phone) should show the sheet.
  useEffect(() => {
    if (pairing && pairing.stage !== 'done') setAdding(true)
  }, [pairing])
  return (
    <Page title="Settings">
      <Phones onAdd={() => setAdding(true)} />
      <General />
      <Shortcuts />
      <HistorySettings />
      <DeepSection />
      <PhoneControl />
      <CallAudio />
      <Cache />
      <Group label="About">
        <Row title="Version" trailing={<span className="text-ink/60">{version}</span>} />
        <Row title="This computer" sub={fingerprint ? `Key ${fingerprint.match(/.{1,4}/g)?.join(' ')}` : undefined} trailing={<span className="text-ink/60">{desktopName}</span>} />
      </Group>
      <AddPhone open={adding} onClose={() => setAdding(false)} />
    </Page>
  )
}

function Phones({ onAdd }: { onAdd: () => void }) {
  const phones = useSnapshotPart((s) => s.phones)
  const notes = useSnapshotPart((s) => s.notes)
  const keysAvailable = useSnapshotPart((s) => s.keysAvailable)
  const now = useNow(30_000)
  const [confirm, setConfirm] = useState<string | null>(null)
  return (
    <>
      <Group label="Phones">
        {phones.map((phone) => (
          <Row
            key={phone.id}
            title={phone.name}
            sub={phone.connected ? `${pathLabel(phone.path)}, connected` : `${phone.path ? pathLabel(phone.path) : 'Away'}, last seen ${timeAgo(phone.lastSeen, now).toLowerCase()}`}
            leading={<span className={`h-2 w-2 shrink-0 rounded-full ${phone.connected ? 'bg-ink' : 'bg-ink/25'}`} />}
            trailing={
              confirm === phone.id ? (
                <div className="flex gap-2">
                  <Pill onClick={() => setConfirm(null)}>Keep</Pill>
                  <Pill
                    active
                    onClick={() => {
                      setConfirm(null)
                      void calm.invoke('unpair', phone.id)
                    }}
                  >
                    Unpair
                  </Pill>
                </div>
              ) : (
                <Pill onClick={() => setConfirm(phone.id)}>Unpair</Pill>
              )
            }
          />
        ))}
        {notes.usb ? <Row title="USB cable" sub={notes.usb} /> : null}
        {keysAvailable ? (
          <Row title="Add a phone" leading={<Icon icon={Add01Icon} size={18} />} onClick={onAdd} />
        ) : (
          <Row title="Pairing is off" sub={notes.keys ?? 'There is no safe place to keep the pairing key.'} dim />
        )}
      </Group>
    </>
  )
}

function AddPhone({ open, onClose }: { open: boolean; onClose: () => void }) {
  const [refreshing, setRefreshing] = useState(false)
  const pairing = useSnapshotPart((s) => s.pairing)
  const allCandidates = useSnapshotPart((s) => s.candidates)
  useEffect(() => {
    if (!open) return
    const refresh = () => {
      setRefreshing(true)
      void calm.invoke('refreshCandidates').finally(() => setRefreshing(false))
    }
    refresh()
    const timer = setInterval(refresh, 5000)
    return () => clearInterval(timer)
  }, [open])
  const [qrText, setQrText] = useState<string | null>(null)
  const busy = pairing !== null
  useEffect(() => {
    if (!open || busy) return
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
  }, [open, busy])
  useEffect(() => {
    if (pairing?.stage !== 'done') return
    const timer = setTimeout(onClose, 1400)
    return () => clearTimeout(timer)
  }, [pairing?.stage, onClose])

  const close = () => {
    if (pairing && pairing.stage !== 'done') void calm.invoke('pairCancel')
    onClose()
  }
  const candidates = allCandidates.filter((c) => !c.paired)
  return (
    <Sheet open={open} onClose={close} title={pairing ? (pairing.stage === 'confirm' ? `Pair with ${pairing.name}?` : pairing.name) : 'Add a phone'}>
      <AnimatePresence mode="wait" initial={false}>
        {pairing ? (
          <motion.div key={pairing.stage} initial={{ opacity: 0, y: 8 }} animate={{ opacity: 1, y: 0 }} exit={{ opacity: 0 }} transition={softSpring} className="px-1">
            {pairing.stage === 'connecting' ? <div className="py-6 text-[15px] text-ink/60">Connecting</div> : null}
            {pairing.stage === 'code' ? (
              <div className="flex flex-col gap-4 py-2">
                <div>
                  <div className="selectable font-mono text-[48px] font-light tracking-[0.2em] tabular-nums">
                    {pairing.code.slice(0, 3)} {pairing.code.slice(3)}
                  </div>
                  <OpenFor until={pairing.until} />
                </div>
                <div className="text-[14.5px] leading-relaxed text-ink/60">Tap Pair on the phone if it shows the same code.</div>
                <div>
                  <GhostButton onClick={close}>Cancel</GhostButton>
                </div>
              </div>
            ) : null}
            {pairing.stage === 'confirm' ? (
              <div className="flex flex-col gap-4 py-2">
                <div>
                  <div className="selectable font-mono text-[48px] font-light tracking-[0.2em] tabular-nums">
                    {pairing.code.slice(0, 3)} {pairing.code.slice(3)}
                  </div>
                  <OpenFor until={pairing.until} />
                </div>
                <div className="text-[14.5px] leading-relaxed text-ink/60">This phone scanned the code. Pair only if it's yours and it shows the same code.</div>
                <div className="flex gap-2">
                  <SolidButton onClick={() => void calm.invoke('qrConfirm')}>Pair</SolidButton>
                  <GhostButton onClick={close}>Cancel</GhostButton>
                </div>
              </div>
            ) : null}
            {pairing.stage === 'done' ? <div className="py-6 text-[17px]">Paired</div> : null}
            {pairing.stage === 'failed' ? (
              <div className="flex flex-col gap-4 py-2">
                <div className="text-[15px] leading-relaxed">{pairing.message}</div>
                <div className="flex gap-2">
                  <SolidButton onClick={() => void calm.invoke('pairCancel')}>Try again</SolidButton>
                  <GhostButton onClick={close}>Close</GhostButton>
                </div>
              </div>
            ) : null}
          </motion.div>
        ) : (
          <motion.div key="list" initial={{ opacity: 0 }} animate={{ opacity: 1 }} exit={{ opacity: 0 }}>
            <div className="px-1 pb-3 text-[14px] leading-relaxed text-ink/60">{'On your phone: Settings > Computers > Pair a computer.'}</div>
            <div className="overflow-hidden rounded-[20px] bg-ink/[0.07] liquid:bg-surface liquid:glass-rim [&>*+*]:border-t [&>*+*]:border-ink/[0.07]">
              {candidates.map((c, i) => (
                <Rise key={c.key} index={i}>
                  <CandidateRow candidate={c} />
                </Rise>
              ))}
              <Row
                title={<span className="text-ink/50">{candidates.length ? 'Looking for more' : 'Looking for phones'}</span>}
                trailing={
                  <motion.span animate={{ rotate: refreshing ? 180 : 0 }} transition={softSpring} className="grid text-ink/40">
                    <Icon icon={Refresh01Icon} size={16} />
                  </motion.span>
                }
              />
              <TypedAddress />
            </div>
            {qrText ? <PairQr text={qrText} /> : null}
          </motion.div>
        )}
      </AnimatePresence>
    </Sheet>
  )
}

/** The pairing link as a QR code, dark on white so a phone reads it in dark mode too. */
function PairQr({ text }: { text: string }) {
  const { size, d } = useMemo(() => qrPath(qrMatrix(text)), [text])
  return (
    <div className="flex flex-col items-center gap-3 px-1 pt-5">
      <svg viewBox={`0 0 ${size} ${size}`} width={180} height={180} shapeRendering="crispEdges" className="rounded-[14px]" role="img" aria-label="Pairing QR code">
        <rect width={size} height={size} fill="#fff" />
        <path d={d} fill="#000" />
      </svg>
      <div className="text-center text-[13.5px] leading-relaxed text-ink/60">{'Or scan with your phone: Settings > Computers > Pair a computer > Scan QR code'}</div>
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

function DeepSection() {
  const settings = useSnapshotPart((s) => s.settings)
  const extensionConnected = useSnapshotPart((s) => s.extensionConnected)
  const toast = useToast()
  const [known, setKnown] = useState<string[]>([])
  const [app, setApp] = useState('')
  const [site, setSite] = useState('')
  useEffect(() => {
    void calm.invoke('desktopApps').then(setKnown)
  }, [])
  const { blockedApps, blockedSites, extensionToken } = settings
  const addApp = (name: string) => {
    const value = name.trim()
    if (!value || blockedApps.some((a) => a.toLowerCase() === value.toLowerCase())) return
    void calm.invoke('setSettings', { blockedApps: [...blockedApps, value] })
    setApp('')
  }
  const addSite = () => {
    const value = site
      .trim()
      .toLowerCase()
      .replace(/^https?:\/\//, '')
      .replace(/\/.*$/, '')
      .replace(/^www\./, '')
    if (!value || !value.includes('.') || blockedSites.includes(value)) return
    void calm.invoke('setSettings', { blockedSites: [...blockedSites, value] })
    setSite('')
  }
  const suggestions = known.filter((k) => !blockedApps.some((a) => a.toLowerCase() === k.toLowerCase())).slice(0, 8)
  const [sheet, setSheet] = useState<'apps' | 'sites' | null>(null)
  const listed = (items: string[]) => (items.length ? items.join(', ') : 'None yet')

  return (
    <>
      <Group label="Deep mode on this computer">
        <Row title="Apps to close" sub={listed(blockedApps)} onClick={() => setSheet('apps')} trailing={<Icon icon={ArrowRight01Icon} size={16} className="text-ink/35" />} />
        <Row
          title="Sites to block"
          sub={blockedSites.length || extensionConnected ? listed(blockedSites) : 'None yet, needs the Chrome extension'}
          onClick={() => setSheet('sites')}
          trailing={<Icon icon={ArrowRight01Icon} size={16} className="text-ink/35" />}
        />
      </Group>
      <Sheet open={sheet === 'apps'} onClose={() => setSheet(null)} title="Apps to close">
        <div className="px-1 pb-2">
          <Chips items={blockedApps} onRemove={(a) => void calm.invoke('setSettings', { blockedApps: blockedApps.filter((x) => x !== a) })} />
          <div className="pt-3">
            <PillField value={app} onChange={setApp} onSubmit={() => addApp(app)} placeholder="App name" trailing={<RoundButton icon={Add01Icon} label="Add app" size={38} active={!!app.trim()} onClick={() => addApp(app)} />} />
          </div>
          {suggestions.length ? (
            <div className="flex flex-wrap gap-1.5 pt-2.5">
              {suggestions.map((s) => (
                <button key={s} onClick={() => addApp(s)} className="h-7 rounded-full px-2.5 text-[12.5px] text-ink/55 ring-1 ring-ink/15 hover:text-ink hover:ring-ink/35">
                  {s}
                </button>
              ))}
            </div>
          ) : null}
        </div>
      </Sheet>
      <Sheet open={sheet === 'sites'} onClose={() => setSheet(null)} title="Sites to block">
        <div className="px-1 pb-3">
          <Chips items={blockedSites} onRemove={(s) => void calm.invoke('setSettings', { blockedSites: blockedSites.filter((x) => x !== s) })} />
          <div className="pt-3">
            <PillField value={site} onChange={setSite} onSubmit={addSite} placeholder="example.com" trailing={<RoundButton icon={Add01Icon} label="Add site" size={38} active={!!site.trim()} onClick={addSite} />} />
          </div>
        </div>
        <Group label="Site blocker for Chrome">
          <Row
            title={extensionConnected ? 'Connected' : 'Not connected'}
            trailing={<Pill onClick={() => void calm.invoke('openExtensionFolder')}>Show folder</Pill>}
          />
          <Row
            title="Extension key"
            sub={<span className="font-mono">{extensionToken.slice(0, 8)}...</span>}
            trailing={
              <div className="flex gap-2">
                <RoundButton
                  icon={Copy01Icon}
                  label="Copy key"
                  size={34}
                  onClick={() => {
                    void navigator.clipboard.writeText(extensionToken)
                    toast('Key copied')
                  }}
                />
                <Pill
                  onClick={() => {
                    const bytes = crypto.getRandomValues(new Uint8Array(16))
                    void calm.invoke('setSettings', { extensionToken: [...bytes].map((b) => b.toString(16).padStart(2, '0')).join('') })
                    toast('New key made, paste it in the extension again')
                  }}
                >
                  New key
                </Pill>
              </div>
            }
          />
        </Group>
        {extensionConnected ? null : (
          <div className="px-2 pb-2 pt-3 text-[13px] leading-relaxed text-ink/50">Load the extension folder in chrome://extensions, then paste the key in its options.</div>
        )}
      </Sheet>
    </>
  )
}

function Chips({ items, onRemove }: { items: string[]; onRemove: (item: string) => void }) {
  if (!items.length) return <div className="text-[13px] text-ink/40">None yet</div>
  return (
    <div className="flex flex-wrap gap-1.5">
      <AnimatePresence initial={false}>
        {items.map((item) => (
          <motion.span
            key={item}
            layout
            initial={{ opacity: 0, scale: 0.9 }}
            animate={{ opacity: 1, scale: 1 }}
            exit={{ opacity: 0, scale: 0.9 }}
            transition={softSpring}
            className="inline-flex h-8 items-center gap-1 rounded-full bg-surface-strong pl-3 pr-1 text-[13.5px] liquid:glass-rim"
          >
            {item}
            <button onClick={() => onRemove(item)} aria-label={`Remove ${item}`} className="grid h-6 w-6 place-items-center rounded-full text-ink/50 hover:text-ink">
              <Icon icon={Cancel01Icon} size={13} />
            </button>
          </motion.span>
        ))}
      </AnimatePresence>
    </div>
  )
}

function General() {
  const settings = useSnapshotPart((s) => s.settings)
  const os = useSnapshotPart((s) => s.os)
  const notes = useSnapshotPart((s) => s.notes)
  const usagePhoneOff = useSnapshotPart((s) => s.usagePhoneOff)

  return (
    <Group label="This computer">
      <Row
        title="Share clipboard"
        sub="Copy on one, paste on the other"
        trailing={<Switch label="Share clipboard" checked={settings.clipboardSync} onChange={(on) => void calm.invoke('setSettings', { clipboardSync: on })} />}
      />
      <Row
        title="Open at login"
        trailing={<Switch label="Open at login" checked={settings.startAtLogin} onChange={(on) => void calm.invoke('setSettings', { startAtLogin: on })} />}
      />
      {os === 'darwin' ? (
        <Row title="Send to phone from Finder" sub="Use Open With > CalmOS, or drop files on the Dock icon" />
      ) : (
        <Row
          title="Send to phone in right-click menus"
          sub={os === 'win32' ? 'Right-click a file, then Send to > Phone (CalmOS)' : 'Adds Send to phone to Files, Dolphin and Nemo'}
          trailing={
            <Switch
              label="Send to phone in right-click menus"
              checked={settings.sendToMenus}
              onChange={(on) => void calm.invoke('setSettings', { sendToMenus: on })}
            />
          }
        />
      )}
      {os === 'darwin' ? (
        <Row
          title="Style"
          trailing={
            <div className="w-[220px]">
              <Segmented
                options={[
                  { value: 'liquid', label: 'Liquid glass' },
                  { value: 'paper', label: 'Paper' },
                ]}
                value={settings.look}
                onChange={(look) => void calm.invoke('setSettings', { look })}
              />
            </div>
          }
        />
      ) : null}
      {os === 'darwin' ? (
        <Row
          title="Hide from Dock in the background"
          trailing={
            <Switch
              label="Hide from Dock in the background"
              checked={settings.hideDockInBackground}
              onChange={(on) => void calm.invoke('setSettings', { hideDockInBackground: on })}
            />
          }
        />
      ) : null}
      <Row
        title="Pictures from notifications"
        sub="Photos, pictures and senders' faces from your phone"
        trailing={
          <Switch
            label="Pictures from notifications"
            checked={settings.notifPictures !== false}
            onChange={(on) => void calm.invoke('setSettings', { notifPictures: on })}
          />
        }
      />
      <Row title="Send a test notification" onClick={() => void calm.invoke('testNotice')} />
      <Row
        title="Share anonymous usage"
        sub={usagePhoneOff ? 'Off on your phone' : undefined}
        trailing={<Switch label="Share anonymous usage" checked={settings.shareUsage} onChange={(on) => void calm.invoke('setSettings', { shareUsage: on })} />}
      />
      {notes.tray ? <Row title="Menu bar icon" sub={notes.tray} dim /> : null}
      {notes.activity ? <Row title="Screen time" sub={notes.activity} dim /> : null}
    </Group>
  )
}

/** Every global shortcut: set, change or turn off, with the reason when one can't be saved. */
function Shortcuts() {
  const states = useSnapshotPart((s) => s.shortcuts)
  const note = useSnapshotPart((s) => s.notes.shortcut)
  const [active, setActive] = useState<ShortcutId | null>(null)
  // While a row records, CalmOS's own shortcuts step aside so their keys reach it.
  useEffect(() => {
    void calm.invoke('shortcutRecording', active !== null)
  }, [active])
  useEffect(() => () => void calm.invoke('shortcutRecording', false), [])
  return (
    <>
      <Group label="Keyboard shortcuts">
        {SHORTCUT_IDS.map((id) => (
          <ShortcutRow
            key={id}
            id={id}
            state={states[id]}
            active={active === id}
            onRecording={(on) => setActive((current) => (on ? id : current === id ? null : current))}
          />
        ))}
        {note ? <Row title="Confirming shortcuts" sub={note} dim /> : null}
      </Group>
      <div className="px-1.5 pt-2 text-[12.5px] text-ink/45">A shortcut here works everywhere, so it takes over the same keys inside other apps.</div>
    </>
  )
}

function ShortcutRow({ id, state, active, onRecording }: { id: ShortcutId; state: ShortcutState; active: boolean; onRecording: (on: boolean) => void }) {
  const [refused, setRefused] = useState<string | null>(null)
  const [saving, setSaving] = useState(false)
  const save = async (accelerator: string) => {
    setSaving(true)
    try {
      const outcome = await calm.invoke('setShortcut', id, accelerator)
      setRefused(outcome.ok ? null : outcome.reason)
    } catch {
      setRefused('This shortcut was not saved')
    } finally {
      setSaving(false)
    }
  }
  const recorder = useHotkeyRecorder({
    validate: (hotkey) => acceleratorFromHotkey(hotkey) !== null,
    onRecord: (hotkey) => {
      const accelerator = acceleratorFromHotkey(hotkey)
      if (accelerator) void save(accelerator)
    },
  })
  const recording = recorder.isRecording
  useEffect(() => {
    onRecording(recording)
    if (recording) setRefused(null)
  }, [recording])
  // Another row started recording: this one stops.
  useEffect(() => {
    if (!active && recorder.isRecording) recorder.cancelRecording()
  }, [active])
  const label = SHORTCUT_LABELS[id]
  const sub = refused ? (
    <span className="block whitespace-normal text-ink/70">{refused}</span>
  ) : recording ? (
    'Press the new keys, or Esc'
  ) : state.note ? (
    <span className="block whitespace-normal">{state.note}</span>
  ) : !state.accelerator ? (
    'Off'
  ) : undefined
  return (
    <Row
      title={label}
      sub={sub}
      trailing={
        recording ? (
          <Pill active onClick={recorder.cancelRecording}>
            Press keys
          </Pill>
        ) : state.accelerator ? (
          <div className="flex items-center gap-1.5">
            <button
              onClick={recorder.startRecording}
              disabled={saving}
              aria-label={`Change the ${label} shortcut`}
              className={`rounded-[8px] p-1 transition-opacity hover:opacity-70 ${state.on ? '' : 'opacity-45'}`}
            >
              <Keys accelerator={state.accelerator} />
            </button>
            <button
              onClick={() => void save('')}
              disabled={saving}
              aria-label={`Turn off the ${label} shortcut`}
              title="Turn off"
              className="grid h-7 w-7 place-items-center rounded-full text-ink/45 transition-colors hover:text-ink"
            >
              <Icon icon={Cancel01Icon} size={13} />
            </button>
          </div>
        ) : (
          <Pill onClick={recorder.startRecording} disabled={saving}>
            Set
          </Pill>
        )
      }
    />
  )
}

const KEEP_FOR: { value: `${HistoryKeepDays}`; label: string }[] = [
  { value: '0', label: 'Forever' },
  { value: '365', label: '1 year' },
  { value: '90', label: '90 days' },
  { value: '30', label: '30 days' },
]

/** The notification history (main/history.ts): on or off, how long, how much, and Clear. */
function HistorySettings() {
  const on = useSnapshotPart((s) => s.settings.notifHistory !== false)
  const days = useSnapshotPart((s) => s.settings.notifHistoryDays ?? 0)
  const toast = useToast()
  const [stats, setStats] = useState<HistoryStats | null>(null)
  const [confirm, setConfirm] = useState(false)
  const [busy, setBusy] = useState(false)
  const refresh = () => void calm.invoke('historyStats').then(setStats)
  useEffect(refresh, [])
  usePush((event) => event.type === 'history' && refresh())
  const clear = async () => {
    setConfirm(false)
    setBusy(true)
    await calm.invoke('historyClear')
    setBusy(false)
    refresh()
    toast('Notification history cleared')
  }
  const count = stats?.count ?? 0
  return (
    <Group label="Notification history">
      <Row
        title="Save notification history"
        sub="Every notification from your phone, kept on this computer only"
        trailing={<Switch label="Save notification history" checked={on} onChange={(next) => void calm.invoke('setSettings', { notifHistory: next })} />}
      />
      <Row
        title="Keep for"
        trailing={
          <div className="w-[330px]">
            <Segmented
              options={KEEP_FOR}
              value={`${days}` as `${HistoryKeepDays}`}
              onChange={(value) => void calm.invoke('setSettings', { notifHistoryDays: Number(value) as HistoryKeepDays })}
            />
          </div>
        }
      />
      <Row
        title={stats ? (count === 1 ? '1 notification' : `${count.toLocaleString()} notifications`) : 'History on this computer'}
        sub={stats ? `${bytesLabel(stats.bytes)} on disk` : undefined}
        trailing={
          confirm ? (
            <div className="flex gap-2">
              <Pill onClick={() => setConfirm(false)}>Keep</Pill>
              <Pill active onClick={() => void clear()}>
                Clear all
              </Pill>
            </div>
          ) : (
            <Pill disabled={busy || !count} onClick={() => setConfirm(true)}>
              Clear history
            </Pill>
          )
        }
      />
      {confirm ? <Row title={`Delete ${count === 1 ? 'this notification' : `all ${count.toLocaleString()} notifications`} from this computer?`} sub="This can't be undone." /> : null}
    </Group>
  )
}

/** What is kept on disk from the phone (see main/cache.ts), and a way to drop it. */
function Cache() {
  const toast = useToast()
  const [size, setSize] = useState<number | null>(null)
  const [busy, setBusy] = useState(false)
  useEffect(() => {
    void calm.invoke('cacheSize').then(setSize)
  }, [])
  const clear = async () => {
    setBusy(true)
    await calm.invoke('cacheClear')
    setSize(await calm.invoke('cacheSize'))
    setBusy(false)
    toast('Cache cleared')
  }
  return (
    <Group label="Cache">
      <Row
        title="Photos, files and lists from the phone"
        sub="Kept so screens open right away"
        trailing={
          <div className="flex items-center gap-3">
            <span className="text-ink/60">{size === null ? '' : bytesLabel(size)}</span>
            <Pill disabled={busy || !size} onClick={() => void clear()}>
              Clear
            </Pill>
          </div>
        }
      />
    </Group>
  )
}

function CallAudio() {
  const [status, setStatus] = useState<CallAudioStatus | null>(null)
  const [busy, setBusy] = useState(false)
  useEffect(() => {
    void calm.invoke('callAudioStatus').then(setStatus)
  }, [])
  if (!status) return null
  return (
    <Group label="Call audio">
      {!status.supported ? (
        <Row title="Calls stay on the phone" sub={status.reason} dim />
      ) : (
        <>
          {status.checks.map((c) => (
            <Row key={c.label} title={c.label} sub={c.detail} trailing={<span className={c.ok ? 'text-ink/70' : 'text-ink/40'}>{c.ok ? 'Ready' : 'Missing'}</span>} />
          ))}
          <Row
            title={status.configured ? 'Hands-free is set up' : 'Use this computer for call audio'}
            sub={
              status.configured
                ? 'Pair the phone with this computer over Bluetooth, then pick it as the call device on the phone'
                : 'Lets PipeWire act as a Bluetooth headset for the phone'
            }
            trailing={
              <Pill
                disabled={busy || status.checks.some((c) => !c.ok)}
                onClick={() => {
                  setBusy(true)
                  void calm
                    .invoke('callAudioSetup')
                    .then(setStatus)
                    .finally(() => setBusy(false))
                }}
              >
                {status.configured ? 'Set up again' : 'Set up'}
              </Pill>
            }
          />
        </>
      )}
    </Group>
  )
}
