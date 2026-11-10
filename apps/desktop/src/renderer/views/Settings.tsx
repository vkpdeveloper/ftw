import { Add01Icon, Cancel01Icon, Copy01Icon, Refresh01Icon } from '@hugeicons/core-free-icons'
import { AnimatePresence, motion } from 'motion/react'
import { useEffect, useState } from 'react'
import type { CallAudioStatus, Candidate, Snapshot } from '../../shared/bridge'
import { calm, timeAgo, useNow, useSnapshot } from '../lib/calm'
import { pathLabel, shortcutLabel } from '../lib/format'
import { GhostButton, Group, Icon, Page, Pill, PillField, RoundButton, Rise, Row, Sheet, softSpring, SolidButton, Switch, useToast } from '../ui/kit'

export function Settings() {
  const snap = useSnapshot()
  const [adding, setAdding] = useState(false)
  // A pairing that finishes or starts elsewhere (tray, phone) should show the sheet.
  useEffect(() => {
    if (snap.pairing && snap.pairing.stage !== 'done') setAdding(true)
  }, [snap.pairing])
  return (
    <Page title="Settings">
      <Phones snap={snap} onAdd={() => setAdding(true)} />
      <DeepSection snap={snap} />
      <General snap={snap} />
      <CallAudio />
      <Group label="About">
        <Row title="Version" trailing={<span className="text-ink/60">{snap.version}</span>} />
        <Row title="This computer" sub={snap.fingerprint ? `Key ${snap.fingerprint.match(/.{1,4}/g)?.join(' ')}` : undefined} trailing={<span className="text-ink/60">{snap.desktopName}</span>} />
      </Group>
      <AddPhone snap={snap} open={adding} onClose={() => setAdding(false)} />
    </Page>
  )
}

function Phones({ snap, onAdd }: { snap: Snapshot; onAdd: () => void }) {
  const now = useNow(30_000)
  const [confirm, setConfirm] = useState<string | null>(null)
  return (
    <>
      <Group label="Phones">
        {snap.phones.map((phone) => (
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
        {snap.keysAvailable ? (
          <Row title="Add a phone" leading={<Icon icon={Add01Icon} size={18} />} onClick={onAdd} />
        ) : (
          <Row title="Pairing is off" sub={snap.notes.keys ?? 'There is no safe place to keep the pairing key.'} dim />
        )}
      </Group>
    </>
  )
}

function AddPhone({ snap, open, onClose }: { snap: Snapshot; open: boolean; onClose: () => void }) {
  const [refreshing, setRefreshing] = useState(false)
  const pairing = snap.pairing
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
  useEffect(() => {
    if (pairing?.stage !== 'done') return
    const timer = setTimeout(onClose, 1400)
    return () => clearTimeout(timer)
  }, [pairing?.stage, onClose])

  const close = () => {
    if (pairing && pairing.stage !== 'done') void calm.invoke('pairCancel')
    onClose()
  }
  const candidates = snap.candidates.filter((c) => !c.paired)
  return (
    <Sheet open={open} onClose={close} title={pairing ? pairing.name : 'Add a phone'}>
      <AnimatePresence mode="wait" initial={false}>
        {pairing ? (
          <motion.div key={pairing.stage} initial={{ opacity: 0, y: 8 }} animate={{ opacity: 1, y: 0 }} exit={{ opacity: 0 }} transition={softSpring} className="px-1">
            {pairing.stage === 'connecting' ? <div className="py-6 text-[15px] text-ink/60">Connecting</div> : null}
            {pairing.stage === 'code' ? (
              <div className="flex flex-col gap-4 py-2">
                <div className="selectable font-mono text-[48px] font-light tracking-[0.2em] tabular-nums">
                  {pairing.code.slice(0, 3)} {pairing.code.slice(3)}
                </div>
                <div className="text-[14.5px] leading-relaxed text-ink/60">Tap Pair on the phone if it shows the same code.</div>
                <div>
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
            <div className="px-1 pb-3 text-[14px] leading-relaxed text-ink/60">
              {'On your phone, open Settings > Computers, turn on Connect to computers, then tap Pair a computer. It shows up here when it is on the same Wi-Fi or Tailscale.'}
            </div>
            <div className="overflow-hidden rounded-[20px] bg-ink/[0.07] [&>*+*]:border-t [&>*+*]:border-ink/[0.07]">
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
            </div>
          </motion.div>
        )}
      </AnimatePresence>
    </Sheet>
  )
}

function CandidateRow({ candidate }: { candidate: Candidate }) {
  return (
    <Row
      title={candidate.name}
      sub={`${pathLabel(candidate.path)}, ${candidate.host}`}
      onClick={() => void calm.invoke('pair', candidate.key)}
      trailing={<span className="text-[13.5px] text-ink/60">Pair</span>}
    />
  )
}

function DeepSection({ snap }: { snap: Snapshot }) {
  const toast = useToast()
  const [known, setKnown] = useState<string[]>([])
  const [app, setApp] = useState('')
  const [site, setSite] = useState('')
  useEffect(() => {
    void calm.invoke('desktopApps').then(setKnown)
  }, [])
  const { blockedApps, blockedSites, extensionToken } = snap.settings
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

  return (
    <>
      <Group label="Deep mode on this computer">
        <div className="px-[18px] py-3.5">
          <div className="pb-2 text-[15px]">Apps to close</div>
          <Chips items={blockedApps} onRemove={(a) => void calm.invoke('setSettings', { blockedApps: blockedApps.filter((x) => x !== a) })} />
          <div className="pt-2.5">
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
        <div className="px-[18px] py-3.5">
          <div className="pb-2 text-[15px]">Sites to block</div>
          <Chips items={blockedSites} onRemove={(s) => void calm.invoke('setSettings', { blockedSites: blockedSites.filter((x) => x !== s) })} />
          <div className="pt-2.5">
            <PillField value={site} onChange={setSite} onSubmit={addSite} placeholder="example.com" trailing={<RoundButton icon={Add01Icon} label="Add site" size={38} active={!!site.trim()} onClick={addSite} />} />
          </div>
        </div>
        <Row
          title="Site blocker for Chrome"
          sub={snap.extensionConnected ? 'Connected' : 'Load the extension folder in chrome://extensions, then paste the key in its options'}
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
            className="inline-flex h-8 items-center gap-1 rounded-full bg-surface-strong pl-3 pr-1 text-[13.5px]"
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

const KEY_NAMES: Record<string, string> = { Space: 'Space', Enter: 'Enter', Backquote: '`', Slash: '/', Period: '.', Comma: ',', Semicolon: ';', Quote: "'", BracketLeft: '[', BracketRight: ']', Minus: '-', Equal: '=' }

/** KeyboardEvent to an Electron accelerator, or null while only modifiers are down. */
function accelerator(e: KeyboardEvent, mac: boolean): string | null {
  let key: string | undefined
  if (/^Key[A-Z]$/.test(e.code)) key = e.code.slice(3)
  else if (/^Digit\d$/.test(e.code)) key = e.code.slice(5)
  else if (/^F\d{1,2}$/.test(e.code)) key = e.code
  else key = KEY_NAMES[e.code]
  if (!key) return null
  const mods: string[] = []
  if (mac ? e.metaKey : e.ctrlKey) mods.push('CommandOrControl')
  if (mac && e.ctrlKey) mods.push('Control')
  if (!mac && e.metaKey) mods.push('Super')
  if (e.altKey) mods.push('Alt')
  if (e.shiftKey) mods.push('Shift')
  const real = mods.filter((m) => m !== 'Shift')
  if (!real.length && !key.startsWith('F')) return null
  return [...mods, key].join('+')
}

function General({ snap }: { snap: Snapshot }) {
  const { settings, os, notes } = snap
  const [recording, setRecording] = useState(false)
  useEffect(() => {
    if (!recording) return
    const onKey = (e: KeyboardEvent) => {
      e.preventDefault()
      if (e.key === 'Escape') {
        setRecording(false)
        return
      }
      const accel = accelerator(e, os === 'darwin')
      if (!accel) return
      setRecording(false)
      void calm.invoke('setSettings', { shortcut: accel })
    }
    window.addEventListener('keydown', onKey, true)
    return () => window.removeEventListener('keydown', onKey, true)
  }, [recording, os])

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
        title="Ask your phone"
        sub={notes.shortcut ?? (recording ? 'Press the new keys, or Esc' : undefined)}
        trailing={
          <Pill active={recording} onClick={() => setRecording((r) => !r)}>
            <span className="font-mono text-[13px]">{recording ? 'Press keys' : shortcutLabel(settings.shortcut, os)}</span>
          </Pill>
        }
      />
      {notes.tray ? <Row title="Menu bar icon" sub={notes.tray} dim /> : null}
      {notes.activity ? <Row title="Screen time" sub={notes.activity} dim /> : null}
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
