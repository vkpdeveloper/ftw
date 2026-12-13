import { Add01Icon, ArrowRight01Icon, Cancel01Icon, Copy01Icon } from '@hugeicons/core-free-icons'
import { useHotkeyRecorder } from '@tanstack/react-hotkeys'
import { AnimatePresence, motion } from 'motion/react'
import { useCallback, useEffect, useState } from 'react'
import { mutedList, type BannerCorner, type BannerKeepS } from '../../shared/banners'
import type { CallAudioStatus } from '../../shared/bridge'
import { unsharedNote } from '../../shared/buildshares'
import { SHORTCUT_IDS, SHORTCUT_LABELS, type KeyState, type SetShortcutOutcome, type ShortcutState } from '../../shared/shortcuts'
import { inAppShortcuts, type InAppShortcut } from '../../shared/appmenu'
import { hiddenViews } from '../../shared/buildshares'
import type { HistoryKeepDays, HistoryStats } from '../../shared/history'
import { calm, timeAgo, useNow, usePush, useSnapshotPart } from '../lib/calm'
import { useUnshared } from '../lib/buildshares'
import { bytesLabel, pathLabel } from '../lib/format'
import { acceleratorFromHotkey } from '../lib/shortcut'
import { Group, Icon, Keys, Page, Pill, PillField, RoundButton, Row, Segmented, Sheet, softSpring, Switch, useToast } from '../ui/kit'
import { AddPhoneSheet } from './Pairing'
import { PhoneControl } from './PhoneControl'

export function Settings() {
  // Each section reads only its own part of the snapshot, so a transfer's progress renders none of them.
  const pairing = useSnapshotPart((s) => s.pairing)
  const version = useSnapshotPart((s) => s.version)
  const fingerprint = useSnapshotPart((s) => s.fingerprint)
  const desktopName = useSnapshotPart((s) => s.desktopName)
  const [adding, setAdding] = useState(false)
  // A pairing that starts elsewhere (tray, phone) should show the sheet.
  useEffect(() => {
    if (pairing && pairing.stage !== 'done') setAdding(true)
  }, [pairing])
  const closeAdding = useCallback(() => setAdding(false), [])
  return (
    <Page title="Settings">
      <Phones onAdd={() => setAdding(true)} />
      <General />
      <Shortcuts />
      <BannerSettings />
      <HistorySettings />
      <DeepSection />
      <PhoneControl />
      <CallAudio />
      <Cache />
      <Group label="About">
        <Row title="Version" trailing={<span className="text-ink/60">{version}</span>} />
        <Row title="This computer" sub={fingerprint ? `Computer ID ${fingerprint.match(/.{1,4}/g)?.join(' ')}` : undefined} trailing={<span className="text-ink/60">{desktopName}</span>} />
      </Group>
      <AddPhoneSheet open={adding} onClose={closeAdding} />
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
          <div key={phone.id}>
            <Row
              title={phone.name}
              sub={
                confirm === phone.id
                  ? `${phone.name} will need to pair again. History on this computer stays.`
                  : phone.connected
                    ? `${pathLabel(phone.path)}, connected`
                    : `${phone.path ? pathLabel(phone.path) : 'Away'}, last seen ${timeAgo(phone.lastSeen, now).toLowerCase()}`
              }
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
            {/* Said once, under the phone: what its build leaves out, so the missing pages make sense. */}
            {unsharedNote(phone.unshared) ? <div className="-mt-1.5 pb-3 pl-[38px] pr-[18px] text-[12.5px] text-ink/45">{unsharedNote(phone.unshared)}</div> : null}
          </div>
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
          title="Look"
          trailing={
            <div className="w-[220px]">
              <Segmented
                options={[
                  { value: 'liquid', label: 'Glass' },
                  { value: 'paper', label: 'Solid' },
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
          title="Show in the Dock only while the window is open"
          trailing={
            <Switch
              label="Show in the Dock only while the window is open"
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
        sub={usagePhoneOff ? 'Which features are used, never content or names. Off on your phone.' : 'Which features are used, never content or names.'}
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
  const bar = useSnapshotPart((s) => s.barShortcuts)
  const note = useSnapshotPart((s) => s.notes.shortcut)
  // An action's id, or "bar:" and a bar row's id.
  const [active, setActive] = useState<string | null>(null)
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
            label={SHORTCUT_LABELS[id]}
            state={states[id]}
            active={active === id}
            onRecording={(on) => setActive((current) => (on ? id : current === id ? null : current))}
            save={(accelerator) => calm.invoke('setShortcut', id, accelerator)}
            reset={() => calm.invoke('resetShortcut', id)}
          />
        ))}
        {note ? <Row title="Shortcut permission" sub={note} dim /> : null}
      </Group>
      {bar.length ? (
        <Group label="From the bar">
          {bar.map((b) => (
            <ShortcutRow
              key={b.id}
              label={b.title}
              state={b.state}
              active={active === `bar:${b.id}`}
              onRecording={(on) => setActive((current) => (on ? `bar:${b.id}` : current === `bar:${b.id}` ? null : current))}
              save={(accelerator) => calm.invoke('setBarShortcut', b.id, accelerator)}
              removes
            />
          ))}
        </Group>
      ) : null}
      <div className="px-1.5 pt-2 text-[12.5px] text-ink/45">A shortcut here works everywhere, so it takes over the same keys inside other apps.</div>
      <InCalmOS />
    </>
  )
}

/** The keys that work while CalmOS is in front: read only, so people can learn them. */
function InCalmOS() {
  const { main, phoneScreen } = inAppShortcuts(hiddenViews(useUnshared()))
  return (
    <Group label="In CalmOS">
      <KeyList keys={main} />
      <div>
        <div className="px-[18px] pt-3 text-[12.5px] text-ink/45">In the phone screen window</div>
        <KeyList keys={phoneScreen} />
      </div>
    </Group>
  )
}

function KeyList({ keys }: { keys: InAppShortcut[] }) {
  return (
    <div className="grid grid-cols-[repeat(auto-fill,minmax(220px,1fr))] gap-x-6 px-[18px] py-2.5">
      {keys.map((item) => (
        <div key={item.label} className="flex min-h-9 items-center justify-between gap-3 text-[14px]">
          <span className="truncate">{item.label}</span>
          <Keys accelerator={item.accelerator} quiet />
        </div>
      ))}
    </div>
  )
}

function ShortcutRow({
  label,
  state,
  active,
  onRecording,
  save: store,
  reset: storeDefault,
  removes = false,
}: {
  label: string
  /** An action's key carries its default too (ShortcutState), so it can be reset. */
  state: KeyState | ShortcutState
  active: boolean
  onRecording: (on: boolean) => void
  save: (accelerator: string) => Promise<SetShortcutOutcome>
  /** Puts the default back; left out for a bar row's key, which has none. */
  reset?: () => Promise<SetShortcutOutcome>
  /** A bar row's key: the cross takes the row off the list, rather than leaving it off. */
  removes?: boolean
}) {
  const [refused, setRefused] = useState<string | null>(null)
  const [saving, setSaving] = useState(false)
  /** Sets it to [accelerator], or puts its default back with null. */
  const save = async (accelerator: string | null) => {
    setSaving(true)
    try {
      const outcome = accelerator !== null ? await store(accelerator) : storeDefault ? await storeDefault() : ({ ok: true } as const)
      setRefused(outcome.ok ? null : outcome.reason)
    } catch {
      setRefused('This shortcut was not saved')
    } finally {
      setSaving(false)
    }
  }
  // Reset shows only when it would change something.
  const reset = !storeDefault || !('atDefault' in state) || state.atDefault ? null : (
    <button
      onClick={() => void save(null)}
      disabled={saving}
      title={state.default ? 'Back to the shortcut it came with' : 'Back to off, as it came'}
      className="shrink-0 px-1 text-[13px] text-ink/50 transition-colors hover:text-ink"
    >
      Reset
    </button>
  )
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
            {reset}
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
              aria-label={removes ? `Remove the ${label} shortcut` : `Turn off the ${label} shortcut`}
              title={removes ? 'Remove' : 'Turn off'}
              className="grid h-7 w-7 place-items-center rounded-full text-ink/45 transition-colors hover:text-ink"
            >
              <Icon icon={Cancel01Icon} size={13} />
            </button>
          </div>
        ) : (
          <div className="flex items-center gap-1.5">
            {reset}
            <Pill onClick={recorder.startRecording} disabled={saving}>
              Set
            </Pill>
          </div>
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

const KEEP_ON_SCREEN: { value: `${BannerKeepS}`; label: string }[] = [
  { value: '4', label: '4 s' },
  { value: '6', label: '6 s' },
  { value: '10', label: '10 s' },
  { value: '0', label: 'Until dismissed' },
]

const CORNERS: { value: BannerCorner; label: string }[] = [
  { value: 'top', label: 'Top right' },
  { value: 'bottom', label: 'Bottom right' },
]

/** Banners for phone notifications: on or off, how long, which corner, the battery moments, and the apps whose banners are stopped. */
function BannerSettings() {
  const show = useSnapshotPart((s) => s.settings.bannerShow !== false)
  const batteryLow = useSnapshotPart((s) => s.settings.batteryLowBanner !== false)
  const batteryFull = useSnapshotPart((s) => s.settings.batteryFullBanner !== false)
  const phoneName = useSnapshotPart((s) => s.phone?.name || 'your phone')
  const keep = useSnapshotPart((s) => s.settings.bannerKeepS ?? 6)
  const corner = useSnapshotPart((s) => s.settings.bannerCorner)
  const muted = useSnapshotPart((s) => s.settings.bannerMuted)
  const apps = mutedList(muted ?? {})
  return (
    <Group label="Banners">
      <Row
        title="Show banners"
        sub="Notifications from your phone in the corner of the screen"
        trailing={<Switch label="Show banners" checked={show} onChange={(on) => void calm.invoke('setSettings', { bannerShow: on })} />}
      />
      <Row
        title="Keep on screen"
        trailing={
          <div className="w-[330px]">
            <Segmented options={KEEP_ON_SCREEN} value={`${keep}` as `${BannerKeepS}`} onChange={(value) => void calm.invoke('setSettings', { bannerKeepS: Number(value) as BannerKeepS })} />
          </div>
        }
      />
      <Row
        title="Show in"
        trailing={
          <div className="w-[220px]">
            <Segmented options={CORNERS} value={corner} onChange={(bannerCorner) => void calm.invoke('setSettings', { bannerCorner })} />
          </div>
        }
      />
      <Row
        title="Low battery"
        sub={`A banner when ${phoneName} is at 15%`}
        trailing={<Switch label="Low battery" checked={batteryLow} onChange={(on) => void calm.invoke('setSettings', { batteryLowBanner: on })} />}
      />
      <Row
        title="Fully charged"
        sub={`A banner when ${phoneName} is charged`}
        trailing={<Switch label="Fully charged" checked={batteryFull} onChange={(on) => void calm.invoke('setSettings', { batteryFullBanner: on })} />}
      />
      {apps.length ? (
        apps.map((app) => (
          <Row
            key={app.pkg}
            title={app.name}
            sub="Banners stopped on this computer"
            trailing={<Pill onClick={() => void calm.invoke('muteBanners', app.pkg, app.name, false)}>Unmute</Pill>}
          />
        ))
      ) : (
        <Row title="Muted apps" sub="None. Right-click a notification to stop its banners here." />
      )}
    </Group>
  )
}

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
  const contacts = useSnapshotPart((s) => s.settings.barContacts !== false)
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
      <Row
        title="Search or ask history"
        sub="Recent picks and pins, so the bar puts them first"
        trailing={
          <Pill
            onClick={() => {
              void calm.invoke('barRemember', { t: 'clear' })
              toast('Bar history cleared')
            }}
          >
            Clear
          </Pill>
        }
      />
      <Row
        title="Search contacts from the bar"
        sub="Names and numbers from the phone, kept on this computer. Off removes them."
        trailing={<Switch label="Search contacts from the bar" checked={contacts} onChange={(on) => void calm.invoke('setSettings', { barContacts: on })} />}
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
  // Only Linux can be the phone's hands-free headset; elsewhere there is nothing to set up.
  if (!status?.supported) return null
  return (
    <Group label="Call audio">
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
    </Group>
  )
}
