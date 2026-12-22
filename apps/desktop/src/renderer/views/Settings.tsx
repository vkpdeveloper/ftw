import { Add01Icon, ArrowRight01Icon, Cancel01Icon, Copy01Icon, Search01Icon } from '@hugeicons/core-free-icons'
import { useHotkeyRecorder } from '@tanstack/react-hotkeys'
import { AnimatePresence, motion } from 'motion/react'
import { useCallback, useEffect, useMemo, useRef, useState, type ReactNode } from 'react'
import { mutedList, type BannerCorner, type BannerDisplay, type BannerKeepS } from '../../shared/banners'
import type { CallAudioStatus, PhoneHeadsetStatus, PhoneMicStatus } from '../../shared/bridge'
import { unsharedNote } from '../../shared/buildshares'
import { SHORTCUT_IDS, SHORTCUT_LABELS, type KeyState, type SetShortcutOutcome, type ShortcutState } from '../../shared/shortcuts'
import { inAppShortcuts, type InAppShortcut } from '../../shared/appmenu'
import { hiddenViews } from '../../shared/buildshares'
import { HISTORY_DEFAULT_DAYS, type HistoryKeepDays, type HistoryStats } from '../../shared/history'
import { MIRROR_SIZES, type MirrorPrefs, type MirrorSize } from '../../shared/mirrorframe'
import { MUTE_HELP, MUTE_LABEL } from '../../shared/mirroraudio'
import { RELAY_OTHER_ACCOUNT } from '../../shared/routes'
import { matchSections, sectionLabel, type SettingsSectionId } from '../../shared/settingstree'
import { aboutVersion } from '../../shared/updatestatus'
import { calm, timeAgo, useNow, usePush, useSnapshotPart } from '../lib/calm'
import { useUnshared } from '../lib/buildshares'
import { bytesLabel, pathLabel } from '../lib/format'
import { takeSettingsSection } from '../lib/settingsjump'
import { acceleratorFromHotkey } from '../lib/shortcut'
import { Empty, Group, Icon, Keys, Pill, PillField, RoundButton, Row, Segmented, Sheet, softSpring, Switch, useToast } from '../ui/kit'
import { AddPhoneSheet } from './Pairing'
import { PhoneControl } from './PhoneControl'
import { AgentsSettings } from './Agents'

/** What each section draws, by its place in the tree (shared/settingstree.ts). */
const SECTIONS: Record<SettingsSectionId, (props: { onAdd: () => void; callAudio: CallAudioState; phoneMic: PhoneMicState; phoneHeadset: PhoneHeadsetState }) => ReactNode> = {
  phones: ({ onAdd }) => <Phones onAdd={onAdd} />,
  notifications: () => <NotificationSettings />,
  history: () => <HistorySettings />,
  phoneScreen: () => <PhoneScreenSettings />,
  shortcuts: () => <Shortcuts />,
  deep: () => <DeepSection />,
  remote: () => <PhoneControl />,
  mic: ({ phoneMic }) => <PhoneMicSettings state={phoneMic} />,
  headset: ({ phoneHeadset }) => <PhoneHeadsetSettings state={phoneHeadset} />,
  agents: () => <AgentsSettings />,
  computer: () => <General />,
  calls: ({ callAudio }) => <CallAudio state={callAudio} />,
  privacy: () => <Privacy />,
  about: () => <About />,
}

/** Smooth only where the system lets things move. */
const scrollBehavior = (): ScrollBehavior => (window.matchMedia('(prefers-reduced-motion: reduce)').matches ? 'auto' : 'smooth')

export function Settings() {
  const pairing = useSnapshotPart((s) => s.pairing)
  const [adding, setAdding] = useState(false)
  // A pairing that starts elsewhere (tray, phone) should show the sheet.
  useEffect(() => {
    if (pairing && pairing.stage !== 'done') setAdding(true)
  }, [pairing])
  const closeAdding = useCallback(() => setAdding(false), [])
  const onAdd = useCallback(() => setAdding(true), [])
  const callAudio = useCallAudio()
  const phoneMic = usePhoneMic()
  const phoneHeadset = usePhoneHeadset()
  const [query, setQuery] = useState('')
  // Calls is only for computers that can be the phone's hands-free headset (Linux).
  // Phone as a mic and as a headset need a device CalmOS can make: a Mac with its driver, or Linux.
  const hidden = useMemo(
    () =>
      new Set<SettingsSectionId>([
        ...(callAudio.status?.supported ? [] : ['calls' as const]),
        ...(phoneMic.status && !phoneMic.status.supported ? ['mic' as const] : []),
        ...(phoneHeadset.status && !phoneHeadset.status.supported ? ['headset' as const] : []),
      ]),
    [callAudio.status?.supported, phoneMic.status, phoneHeadset.status],
  )
  const shown = useMemo(() => matchSections(query, hidden), [query, hidden])
  const listed = useMemo(() => matchSections('', hidden), [hidden])
  const scroller = useRef<HTMLDivElement>(null)
  const [active, setActive] = useState<SettingsSectionId>('phones')

  /** The section whose heading has passed the top of the page is the one being read. */
  const spy = useCallback(() => {
    const box = scroller.current
    if (!box) return
    const top = box.getBoundingClientRect().top + 96
    let current: SettingsSectionId | null = null
    for (const el of box.querySelectorAll<HTMLElement>('[data-section]')) {
      if (el.getBoundingClientRect().top <= top) current = el.dataset.section as SettingsSectionId
    }
    // Scrolled to the end: the last section, even when it is too short to reach the top.
    const all = box.querySelectorAll<HTMLElement>('[data-section]')
    if (all.length && box.scrollTop + box.clientHeight >= box.scrollHeight - 4) current = all[all.length - 1].dataset.section as SettingsSectionId
    setActive(current ?? shown[0] ?? 'phones')
  }, [shown])
  useEffect(spy, [spy])

  const jump = useCallback((id: SettingsSectionId, behavior: ScrollBehavior = scrollBehavior()) => {
    setQuery('')
    // After the search is cleared, every section is back in place.
    requestAnimationFrame(() => document.getElementById(`settings-${id}`)?.scrollIntoView({ behavior, block: 'start' }))
  }, [])
  // Opened from a note elsewhere ("Change in Settings"): straight to that section.
  useEffect(() => {
    const section = takeSettingsSection()
    if (section) jump(section, 'auto')
  }, [jump])

  return (
    <div ref={scroller} onScroll={spy} className="scroll h-full px-6 pb-32 pt-2">
      <div className="mx-auto flex max-w-[57rem] gap-8">
        <nav aria-label="Settings sections" className="sticky top-0 hidden w-[180px] shrink-0 self-start pt-[124px] min-[920px]:block">
          {listed.map((id) => (
            <button
              key={id}
              onClick={() => jump(id)}
              aria-current={active === id && !query ? 'true' : undefined}
              className={`block w-full truncate rounded-[10px] px-3 py-[7px] text-left text-[13.5px] transition-colors ${
                active === id && !query ? 'bg-ink/[0.07] text-ink' : 'text-ink/60 hover:text-ink'
              } ${query && !shown.includes(id) ? 'opacity-40' : ''}`}
            >
              {sectionLabel(id)}
            </button>
          ))}
        </nav>
        <div className="min-w-0 max-w-2xl flex-1">
          <div className="pb-3 pt-1">
            <motion.h1 className="display truncate text-[30px] leading-tight" initial={{ opacity: 0, y: 6 }} animate={{ opacity: 1, y: 0 }} transition={softSpring}>
              Settings
            </motion.h1>
          </div>
          <PillField
            icon={Search01Icon}
            value={query}
            onChange={setQuery}
            find
            small
            placeholder="Search settings"
            trailing={
              query ? (
                <button onClick={() => setQuery('')} aria-label="Clear search" className="mr-1 grid h-7 w-7 place-items-center rounded-full text-muted hover:bg-surface-strong hover:text-ink">
                  <Icon icon={Cancel01Icon} size={14} />
                </button>
              ) : null
            }
          />
          {/* A narrow window has no room for the list beside the page: the sections sit in a row under the search. */}
          {query ? null : (
            <div className="-mx-1 flex [scrollbar-width:none] gap-1.5 overflow-x-auto px-1 pt-2.5 min-[920px]:hidden">
              {listed.map((id) => (
                <button
                  key={id}
                  onClick={() => jump(id)}
                  className="h-8 shrink-0 rounded-full bg-surface px-3 text-[13px] text-ink/70 hover:bg-surface-strong hover:text-ink liquid:glass"
                >
                  {sectionLabel(id)}
                </button>
              ))}
            </div>
          )}
          {shown.length ? (
            shown.map((id) => {
              const Section = SECTIONS[id]
              return (
                <div key={id} id={`settings-${id}`} data-section={id} className="scroll-mt-2">
                  <Section onAdd={onAdd} callAudio={callAudio} phoneMic={phoneMic} phoneHeadset={phoneHeadset} />
                </div>
              )
            })
          ) : (
            <Empty title={`Nothing in Settings matches "${query.trim()}"`} body="Try another word, like banners, folder or updates." />
          )}
        </div>
      </div>
      <AddPhoneSheet open={adding} onClose={closeAdding} />
    </div>
  )
}

function Phones({ onAdd }: { onAdd: () => void }) {
  const phones = useSnapshotPart((s) => s.phones)
  const notes = useSnapshotPart((s) => s.notes)
  const keysAvailable = useSnapshotPart((s) => s.keysAvailable)
  const relay = useSnapshotPart((s) => s.relay)
  const relayNote = relay.signingIn ? null : relay.otherAccount ? `${RELAY_OTHER_ACCOUNT}.` : relay.error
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
            {unsharedNote(phone.unshared) ? <div className="-mt-1.5 pb-3 pl-[38px] pr-[18px] text-[12.5px] text-muted">{unsharedNote(phone.unshared)}</div> : null}
          </div>
        ))}
        {notes.usb ? <Row title="USB cable" sub={notes.usb} /> : null}
        {keysAvailable ? (
          <div>
            <Row
              title="Relay"
              sub={relay.signingIn ? 'Continue in your browser' : relay.email}
              trailing={
                relay.signingIn ? (
                  <Pill onClick={() => void calm.invoke('relayCancel')}>Cancel</Pill>
                ) : relay.email ? (
                  <Pill onClick={() => void calm.invoke('relaySignOut')}>Sign out</Pill>
                ) : (
                  <Pill onClick={() => void calm.invoke('relaySignIn')}>Sign in with Google</Pill>
                )
              }
            />
            {/* Wraps rather than truncates, as it says what to do. */}
            {relayNote ? <div className="-mt-1.5 pb-3 px-[18px] text-[12.5px] text-muted">{relayNote}</div> : null}
          </div>
        ) : null}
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
            sub={extensionConnected ? 'Sites on the list are blocked in Chrome during deep mode' : 'Set it up once in three steps'}
            trailing={
              <Pill
                onClick={() => {
                  const bytes = crypto.getRandomValues(new Uint8Array(16))
                  void calm.invoke('setSettings', { extensionToken: [...bytes].map((b) => b.toString(16).padStart(2, '0')).join('') })
                  toast('New key made, paste it in the extension again')
                }}
              >
                New key
              </Pill>
            }
          />
          <GuideStep n={1} text="In Chrome, open chrome://extensions and turn on Developer mode, top right." />
          <GuideStep n={2} text="Choose Load unpacked, then pick the CalmOS extension folder." action={<Pill onClick={() => void calm.invoke('openExtensionFolder')}>Show folder</Pill>} />
          <GuideStep
            n={3}
            text={
              <>
                Click the CalmOS site blocker icon in Chrome's toolbar and paste this key: <span className="font-mono">{extensionToken.slice(0, 8)}…</span>
              </>
            }
            action={
              <Pill
                onClick={() => {
                  void navigator.clipboard.writeText(extensionToken)
                  toast('Key copied')
                }}
              >
                <Icon icon={Copy01Icon} size={15} />
                Copy key
              </Pill>
            }
          />
        </Group>
      </Sheet>
    </>
  )
}

/** One numbered step of the site blocker's setup, with its button beside it. */
function GuideStep({ n, text, action }: { n: number; text: ReactNode; action?: ReactNode }) {
  return (
    <div className="flex min-h-[54px] items-center gap-3 px-[18px] py-2.5">
      <span aria-hidden className="grid h-6 w-6 shrink-0 place-items-center rounded-full bg-ink/[0.08] text-[12.5px] font-semibold tabular-nums">
        {n}
      </span>
      <div className="min-w-0 flex-1 text-[14px] leading-snug">
        <span className="sr-only">Step {n}. </span>
        {text}
      </div>
      {action}
    </div>
  )
}

function Chips({ items, onRemove }: { items: string[]; onRemove: (item: string) => void }) {
  if (!items.length) return <div className="text-[13px] text-muted">None yet</div>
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

  return (
    <Group label="This computer">
      <Row
        title="Open at login"
        trailing={<Switch label="Open at login" checked={settings.startAtLogin} onChange={(on) => void calm.invoke('setSettings', { startAtLogin: on })} />}
      />
      <Row
        title="Share clipboard"
        sub="Copy on one, paste on the other"
        trailing={<Switch label="Share clipboard" checked={settings.clipboardSync} onChange={(on) => void calm.invoke('setSettings', { clipboardSync: on })} />}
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
      <SaveTo />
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
      {notes.tray ? <Row title="Menu bar icon" sub={notes.tray} dim /> : null}
      {notes.activity ? <Row title="Screen time" sub={notes.activity} dim /> : null}
    </Group>
  )
}

/** One folder for screenshots, recordings, photos, scans and files from the phone. */
function SaveTo() {
  const saveTo = useSnapshotPart((s) => s.saveTo)
  const toast = useToast()
  const sub = saveTo.missing ? `The folder you chose isn't there now, so things go to ${saveTo.label} meanwhile` : `${saveTo.label}. Screenshots, recordings, photos, scans and files from the phone.`
  return (
    <Row
      title="Save to"
      sub={<span title={saveTo.path}>{sub}</span>}
      trailing={
        <div className="flex items-center gap-1.5">
          {saveTo.chosen || saveTo.missing ? (
            <button
              onClick={() => {
                void calm.invoke('resetSaveFolder')
                toast('Saving to Downloads/CalmOS')
              }}
              title="Back to Downloads/CalmOS"
              className="shrink-0 px-1 text-[13px] text-ink/50 transition-colors hover:text-ink"
            >
              Reset
            </button>
          ) : null}
          <Pill onClick={() => void calm.invoke('showSaveFolder')}>Show</Pill>
          <Pill onClick={() => void calm.invoke('chooseSaveFolder')}>Change…</Pill>
        </div>
      }
    />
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
      <div className="px-1.5 pt-2 text-[12.5px] text-muted">A shortcut here works everywhere, so it takes over the same keys inside other apps.</div>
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
        <div className="px-[18px] pt-3 text-[12.5px] text-muted">In the phone screen window</div>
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
              className="grid h-7 w-7 place-items-center rounded-full text-muted transition-colors hover:text-ink"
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
  { value: '30', label: '30 days' },
  { value: '90', label: '90 days' },
  { value: '365', label: '1 year' },
  { value: '0', label: 'Forever' },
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

const DISPLAYS: { value: BannerDisplay; label: string }[] = [
  { value: 'pointer', label: 'Display with the pointer' },
  { value: 'main', label: 'Main display' },
]

/**
 * Everything about notifications on this computer in one place: banners (on or off, how long, which corner
 * and display), pictures, the battery moments, the apps whose banners are stopped, and a test.
 */
function NotificationSettings() {
  const show = useSnapshotPart((s) => s.settings.bannerShow !== false)
  const pictures = useSnapshotPart((s) => s.settings.notifPictures !== false)
  const display = useSnapshotPart((s) => s.settings.bannerDisplay ?? 'pointer')
  const batteryLow = useSnapshotPart((s) => s.settings.batteryLowBanner !== false)
  const batteryFull = useSnapshotPart((s) => s.settings.batteryFullBanner !== false)
  const phoneName = useSnapshotPart((s) => s.phone?.name || 'your phone')
  const keep = useSnapshotPart((s) => s.settings.bannerKeepS ?? 6)
  const corner = useSnapshotPart((s) => s.settings.bannerCorner)
  const muted = useSnapshotPart((s) => s.settings.bannerMuted)
  const apps = mutedList(muted ?? {})
  return (
    <Group label="Notifications">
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
        title="Corner"
        trailing={
          <div className="w-[220px]">
            <Segmented options={CORNERS} value={corner} onChange={(bannerCorner) => void calm.invoke('setSettings', { bannerCorner })} />
          </div>
        }
      />
      <Row
        title="Show banners on"
        trailing={
          <div className="w-[330px]">
            <Segmented options={DISPLAYS} value={display} onChange={(bannerDisplay) => void calm.invoke('setSettings', { bannerDisplay })} />
          </div>
        }
      />
      <Row
        title="Pictures from notifications"
        sub="Photos, pictures and senders' faces from your phone"
        trailing={<Switch label="Pictures from notifications" checked={pictures} onChange={(on) => void calm.invoke('setSettings', { notifPictures: on })} />}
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
      <Row title="Send a test notification" onClick={() => void calm.invoke('testNotice')} />
    </Group>
  )
}

/** The notification history (main/history.ts): on or off, how long, how much, and Clear. */
function HistorySettings() {
  const on = useSnapshotPart((s) => s.settings.notifHistory !== false)
  const days = useSnapshotPart((s) => s.settings.notifHistoryDays ?? HISTORY_DEFAULT_DAYS)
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
        sub="Every notification's whole text, kept on this computer. Your phone holds what it misses until it is back."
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

/** Usage stats (main/analytics.ts), and what is kept on disk from the phone (main/cache.ts) with a way to drop it. */
function Privacy() {
  const shareUsage = useSnapshotPart((s) => s.settings.shareUsage)
  const usagePhoneOff = useSnapshotPart((s) => s.usagePhoneOff)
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
    <Group label="Privacy and storage">
      <Row
        title="Share anonymous usage"
        sub={usagePhoneOff ? 'Which features are used, never content or names. Off on your phone.' : 'Which features are used, never content or names.'}
        trailing={<Switch label="Share anonymous usage" checked={shareUsage} onChange={(on) => void calm.invoke('setSettings', { shareUsage: on })} />}
      />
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

type CallAudioState = { status: CallAudioStatus | null; setStatus: (status: CallAudioStatus) => void }

/** Whether this computer can be the phone's hands-free headset; read once, as the section list needs it too. */
function useCallAudio(): CallAudioState {
  const [status, setStatus] = useState<CallAudioStatus | null>(null)
  useEffect(() => {
    void calm.invoke('callAudioStatus').then(setStatus)
  }, [])
  return useMemo(() => ({ status, setStatus }), [status])
}

function CallAudio({ state }: { state: CallAudioState }) {
  const { status, setStatus } = state
  const [busy, setBusy] = useState(false)
  // Only Linux can be the phone's hands-free headset; elsewhere there is nothing to set up.
  if (!status?.supported) return null
  return (
    <Group label="Calls">
      {status.checks.map((c) => (
        <Row key={c.label} title={c.label} sub={c.detail} trailing={<span className={c.ok ? 'text-ink/70' : 'text-muted'}>{c.ok ? 'Ready' : 'Missing'}</span>} />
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

type PhoneMicState = { status: PhoneMicStatus | null; setStatus: (status: PhoneMicStatus) => void }

/** The phone mic's status, read again whenever it starts, stops or is set up. */
function usePhoneMic(): PhoneMicState {
  const [status, setStatus] = useState<PhoneMicStatus | null>(null)
  useEffect(() => {
    void calm.invoke('phoneMicStatus').then(setStatus)
  }, [])
  usePush((event) => event.type === 'phoneMic' && void calm.invoke('phoneMicStatus').then(setStatus))
  return useMemo(() => ({ status, setStatus }), [status])
}

/** Installs the Mac driver once, and turns the phone's mic on or off from here. */
function PhoneMicSettings({ state }: { state: PhoneMicState }) {
  const { status, setStatus } = state
  const os = useSnapshotPart((s) => s.os)
  const [busy, setBusy] = useState(false)
  const toast = useToast()
  if (!status?.supported) return null
  const refresh = () => void calm.invoke('phoneMicStatus').then(setStatus)
  const install = (on: boolean) => {
    setBusy(true)
    void calm
      .invoke('phoneMicInstall', on)
      .then((outcome) => {
        if (!outcome.ok) toast(outcome.message)
        refresh()
      })
      .finally(() => setBusy(false))
  }
  return (
    <Group label="Phone as a mic">
      <Row
        title={status.active ? `${status.phone ?? 'The phone'} is your mic` : 'Use the phone as a mic'}
        sub={
          status.active
            ? `Pick “${status.device}” as the input in any app.${status.hold ? ' Held on the phone: it stops when you let go.' : ''}`
            : 'Turn on “Use the phone as a mic” for this computer on the phone, then use the Phone mic tile, or hold to talk in its pad'
        }
        trailing={
          <Pill
            disabled={busy || (!status.active && !status.ready)}
            onClick={() => {
              setBusy(true)
              void calm
                .invoke('phoneMicToggle', !status.active)
                .then((outcome) => {
                  if (outcome.error) toast(outcome.error)
                  else if (outcome.pending) toast('Tap the notification on your phone to turn the mic on')
                  refresh()
                })
                .finally(() => setBusy(false))
            }}
          >
            {status.active ? 'Stop' : 'Turn on'}
          </Pill>
        }
      />
      {status.checks.map((c) => (
        <Row key={c.label} title={c.label} sub={c.detail} trailing={<span className={c.ok ? 'text-ink/70' : 'text-muted'}>{c.ok ? 'Ready' : 'Missing'}</span>} />
      ))}
      {os === 'darwin' ? (
        <Row
          title={status.installed ? 'CalmOS Phone Mic driver is installed' : 'Install the CalmOS Phone Mic driver'}
          sub={
            status.installed
              ? 'Apps list “CalmOS Phone Mic” as an input. It is silent while the phone mic is off.'
              : 'Asks for your Mac password once, puts the driver in /Library/Audio/Plug-Ins/HAL and restarts Core Audio, so sound stops for a second'
          }
          trailing={
            <Pill disabled={busy || (!status.installed && !status.canInstall)} onClick={() => install(!status.installed)}>
              {status.installed ? 'Remove' : 'Install'}
            </Pill>
          }
        />
      ) : null}
      {status.reason ? <Row title="Not ready" sub={status.reason} /> : null}
    </Group>
  )
}

type PhoneHeadsetState = { status: PhoneHeadsetStatus | null; setStatus: (status: PhoneHeadsetStatus) => void }

/**
 * The phone headset's status, read again whenever it starts, stops, pauses
 * for a call or is set up, and when the window comes back to the front, as
 * after switching CalmOS on in System Settings' Microphone pane.
 */
function usePhoneHeadset(): PhoneHeadsetState {
  const [status, setStatus] = useState<PhoneHeadsetStatus | null>(null)
  useEffect(() => {
    const read = () => void calm.invoke('phoneHeadsetStatus').then(setStatus)
    read()
    window.addEventListener('focus', read)
    return () => window.removeEventListener('focus', read)
  }, [])
  usePush((event) => event.type === 'phoneHeadset' && void calm.invoke('phoneHeadsetStatus').then(setStatus))
  return useMemo(() => ({ status, setStatus }), [status])
}

/** Installs the Mac driver once, sends this computer's sound to the phone, and can start it on every connect. */
function PhoneHeadsetSettings({ state }: { state: PhoneHeadsetState }) {
  const { status, setStatus } = state
  const os = useSnapshotPart((s) => s.os)
  const [busy, setBusy] = useState(false)
  const toast = useToast()
  if (!status?.supported) return null
  const refresh = () => void calm.invoke('phoneHeadsetStatus').then(setStatus)
  const install = (on: boolean) => {
    setBusy(true)
    void calm
      .invoke('phoneHeadsetInstall', on)
      .then((outcome) => {
        if (!outcome.ok) toast(outcome.message)
        refresh()
      })
      .finally(() => setBusy(false))
  }
  return (
    <Group label="Phone as a headset">
      <Row
        title={status.active ? `Sound plays on ${status.phone ?? 'the phone'}` : 'Play sound on the phone'}
        sub={
          status.active
            ? status.calling
              ? 'Paused for a call on the phone. It plays again when the call ends.'
              : `“${status.device}” is the output, so this computer stays quiet. A call on the phone pauses what plays here.`
            : 'Turn on “Play the computer’s sound” for this computer on the phone, then hear this computer in whatever the phone plays to'
        }
        trailing={
          <Pill
            disabled={busy || (!status.active && !status.ready)}
            onClick={() => {
              setBusy(true)
              void calm
                .invoke('phoneHeadsetToggle', !status.active)
                .then((outcome) => {
                  if (outcome.error) toast(outcome.error)
                  refresh()
                })
                .finally(() => setBusy(false))
            }}
          >
            {status.active ? 'Stop' : 'Start'}
          </Pill>
        }
      />
      <Row
        title="Start when the phone connects"
        sub="This computer’s sound goes to the phone each time it connects"
        trailing={
          <Switch
            label="Start when the phone connects"
            checked={status.auto}
            onChange={(on) => void calm.invoke('setSettings', { headsetAuto: on }).then(refresh)}
          />
        }
      />
      {status.checks.map((c) => (
        <Row key={c.label} title={c.label} sub={c.detail} trailing={<span className={c.ok ? 'text-ink/70' : 'text-muted'}>{c.ok ? 'Ready' : 'Missing'}</span>} />
      ))}
      {os === 'darwin' ? (
        <Row
          title={status.installed ? 'CalmOS Phone driver is installed' : 'Install the CalmOS Phone driver'}
          sub={
            status.installed
              ? 'The Sound menu lists “CalmOS Phone” as an output. CalmOS picks it while the phone plays, then puts your own output back.'
              : 'Asks for your Mac password once, puts the driver in /Library/Audio/Plug-Ins/HAL and restarts Core Audio, so sound stops for a second'
          }
          trailing={
            <Pill disabled={busy || (!status.installed && !status.canInstall)} onClick={() => install(!status.installed)}>
              {status.installed ? 'Remove' : 'Install'}
            </Pill>
          }
        />
      ) : null}
      {status.reason ? <Row title="Not ready" sub={status.reason} /> : null}
    </Group>
  )
}

const SIZES: { value: MirrorSize; label: string }[] = MIRROR_SIZES.map((size) => ({ value: size, label: size === 'small' ? 'Small' : size === 'medium' ? 'Medium' : 'Large' }))

/** The phone screen window's everyday choices, the same ones its own menu has (main/mirrorwin.ts). */
function PhoneScreenSettings() {
  const os = useSnapshotPart((s) => s.os)
  const [prefs, setPrefs] = useState<MirrorPrefs | null>(null)
  useEffect(() => {
    void calm.invoke('mirrorPrefs').then(setPrefs)
  }, [])
  // Changed in the window's own menu meanwhile.
  usePush((event) => event.type === 'mirrorPrefs' && setPrefs(event.prefs))
  if (!prefs) return <Group label="Phone screen">{null}</Group>
  const set = (patch: Partial<MirrorPrefs>) => {
    setPrefs({ ...prefs, ...patch })
    void calm.invoke('mirrorSetPrefs', patch).then(setPrefs)
  }
  const toggle = (key: 'onTop' | 'allDesktops' | 'framed' | 'awake' | 'sound' | 'mutePhone', title: string, sub?: string, dim = false) => (
    <Row title={title} sub={sub} dim={dim} trailing={<Switch label={title} checked={prefs[key]} onChange={(on) => set({ [key]: on })} />} />
  )
  return (
    <Group label="Phone screen">
      <Row
        title="Default size"
        sub={prefs.size === 'custom' ? 'Resized by hand. Pick one to go back to it.' : undefined}
        trailing={
          <div className="w-[260px]">
            <Segmented options={SIZES} value={prefs.size === 'custom' ? ('' as MirrorSize) : prefs.size} onChange={(size) => set({ size })} />
          </div>
        }
      />
      {toggle('onTop', 'Always on top')}
      {/* Only macOS puts the window on every desktop. */}
      {os === 'darwin' ? toggle('allDesktops', 'Show on all desktops', 'Off keeps it on the desktop it opened on') : null}
      {toggle('framed', 'Show frame', "The phone's frame around its screen")}
      {toggle('awake', 'Keep phone awake while controlling')}
      {toggle('sound', 'Play phone audio here', 'When the phone can send its sound')}
      {toggle('mutePhone', MUTE_LABEL, MUTE_HELP, !prefs.sound)}
    </Group>
  )
}

/** The version and its update state with Check, what's new, this computer's ID, and diagnostics for a bug report. */
function About() {
  const version = useSnapshotPart((s) => s.version)
  const update = useSnapshotPart((s) => s.update)
  const fingerprint = useSnapshotPart((s) => s.fingerprint)
  const desktopName = useSnapshotPart((s) => s.desktopName)
  const line = aboutVersion(version, update)
  const arrow = <Icon icon={ArrowRight01Icon} size={16} className="text-ink/35" />
  return (
    <>
      <Group label="About">
        <Row
          title={line.title}
          sub={line.sub}
          trailing={
            line.button ? (
              <Pill active={update.kind === 'ready'} disabled={!line.button.enabled} onClick={() => void calm.invoke('updateCheck')}>
                {line.button.label}
              </Pill>
            ) : null
          }
        />
        <Row title="What's new" onClick={() => void calm.invoke('aboutDo', 'whatsNew')} trailing={arrow} />
        <Row
          title="This computer"
          sub={fingerprint ? `Computer ID ${fingerprint.match(/.{1,4}/g)?.join(' ')}, matches the one on your phone` : undefined}
          trailing={<span className="text-ink/60">{desktopName}</span>}
        />
      </Group>
      <Group label="Advanced">
        <Row title="Copy diagnostics" sub="Versions and states for a bug report, nothing personal" onClick={() => void calm.invoke('aboutDo', 'diagnostics')} />
      </Group>
    </>
  )
}
