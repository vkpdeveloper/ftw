import { ArrowDown01Icon, Tick02Icon } from '@hugeicons/core-free-icons'
import { AnimatePresence, motion } from 'motion/react'
import { lazy, memo, Suspense, useEffect, useRef, useState, type DragEvent, type ReactNode } from 'react'
import type { View } from '../shared/bridge'
import { isFindKey } from '../shared/listkeys'
import { phoneChoices } from '../shared/pairing'
import { landOn } from '../shared/buildshares'
import { useUnshared } from './lib/buildshares'
import { calm, usePush, useSnapshotPart, useNow } from './lib/calm'
import { pathLabel, sendingLine } from './lib/format'
import { NavContext, openChatNext } from './lib/nav'
import { Dock } from './ui/Dock'
import { focusFind, Icon, softSpring, spring, ToastHost, useToast } from './ui/kit'
import { TooltipProvider } from './ui/Tooltip'
import { Home } from './views/Home'
import { focusNotif, Notifications, showHistory } from './views/Notifications'
import { Messages, textBack } from './views/Messages'
import { Calls } from './views/Calls'
import { Photos } from './views/Photos'
import { Files } from './views/Files'
import { Apps } from './views/Apps'
import { Lists, showList } from './views/Lists'
import { Time } from './views/Time'
import { Settings } from './views/Settings'
import { YoureSet } from './views/Pairing'

// Chats brings the markdown renderer, the biggest single part of the app; it
// loads on its own once the window is idle, so the first frame does not wait for it.
const loadChats = () => import('./views/Chats')
const Chats = lazy(() => loadChats().then((m) => ({ default: memo(m.Chats) })))
requestIdleCallback(() => void loadChats())

// Memoized: each view follows the snapshot itself, so the shell rendering again does not redraw it.
const SCREENS: Record<View, React.ComponentType> = {
  home: memo(Home),
  notifications: memo(Notifications),
  messages: memo(Messages),
  calls: memo(Calls),
  photos: memo(Photos),
  files: memo(Files),
  apps: memo(Apps),
  lists: memo(Lists),
  chats: Chats,
  time: memo(Time),
  settings: memo(Settings),
}

const startView = (new URLSearchParams(location.search).get('view') as View | null) ?? 'home'

/** Pages whose search field Cmd F (Ctrl F) focuses; on Notifications it opens History first. */
const FIND_VIEWS = new Set<View>(['notifications', 'messages', 'calls', 'apps', 'settings'])

export function App() {
  return (
    <ToastHost>
      <TooltipProvider delayDuration={300}>
        <Shell />
      </TooltipProvider>
    </ToastHost>
  )
}

function Shell() {
  const [view, setView] = useState<View>(startView)
  // Bumped to open a view afresh on what the bar picked, even when it is the view showing.
  const [visit, setVisit] = useState(0)
  const [dropping, setDropping] = useState(false)
  const paired = useSnapshotPart((s) => s.phones.length > 0)
  const canDrop = useSnapshotPart((s) => !!s.phone?.connected && s.phone.features.includes('files'))
  const phoneName = useSnapshotPart((s) => s.phone?.name)
  const toast = useToast()
  usePush((event) => {
    if (event.type === 'navigate') setView(event.view)
    if (event.type === 'notifFocus') {
      focusNotif(event.key, event.reply === true)
      setView('notifications')
    }
    if (event.type === 'compose') {
      textBack(event.address, event.name, event.threadId)
      setView('messages')
    }
    if (event.type === 'historyShow') {
      showHistory(event.text)
      setView('notifications')
      setVisit((n) => n + 1)
    }
    if (event.type === 'listShow') {
      showList(event.kind)
      setView('lists')
      setVisit((n) => n + 1)
    }
    if (event.type === 'chatOpen') {
      openChatNext(event.chatId ?? null)
      setView('chats')
      setVisit((n) => n + 1)
    }
    if (event.type === 'otp') toast(`${event.code} copied, from ${event.appName}`)
    if (event.type === 'heldSent') toast(`Sent when ${event.phoneName} came back`)
  })
  useEffect(() => {
    void calm.invoke('track', view)
  }, [view])
  const mac = useSnapshotPart((s) => s.os === 'darwin')
  useEffect(() => {
    const onKey = (event: KeyboardEvent) => {
      if (!isFindKey(event, mac) || !FIND_VIEWS.has(view)) return
      event.preventDefault()
      if (view === 'notifications') showHistory()
      focusFind()
    }
    window.addEventListener('keydown', onKey)
    return () => window.removeEventListener('keydown', onKey)
  }, [view, mac])
  // With no phone paired, phone-only views (dimmed in the dock) fall back to Home.
  useEffect(() => {
    if (!paired && view !== 'settings' && view !== 'time' && view !== 'home') setView('home')
  }, [paired, view])
  // A page this phone's build can't fill (left out of the dock and the menu) falls back to Home too.
  const unshared = useUnshared()
  useEffect(() => {
    const to = landOn(view, unshared)
    if (to !== view) setView(to)
  }, [unshared, view])

  const Screen = SCREENS[view]

  const onDrop = (event: DragEvent) => {
    event.preventDefault()
    setDropping(false)
    if (!canDrop) return
    const paths = [...event.dataTransfer.files].map((f) => calm.pathForFile(f)).filter(Boolean)
    if (!paths.length) return
    void calm.invoke('sendFiles', paths)
    toast(sendingLine(paths.length, phoneName ?? 'the phone'))
  }

  return (
    <NavContext.Provider value={setView}>
    <div
      className="flex h-full flex-col"
      onDragOver={(e) => {
        // Files takes drops itself, into the folder that is open.
        if (view === 'files' || ![...e.dataTransfer.types].includes('Files')) return
        e.preventDefault()
        setDropping(true)
      }}
      onDragLeave={(e) => {
        if (e.currentTarget === e.target || !e.relatedTarget) setDropping(false)
      }}
      onDrop={onDrop}
    >
      <Header home={view === 'home'} />
      <main className="relative min-h-0 flex-1">
        <AnimatePresence mode="wait" initial={false}>
          <motion.div
            key={`${view}:${visit}`}
            className="absolute inset-0"
            initial={{ opacity: 0, y: 6 }}
            animate={{ opacity: 1, y: 0 }}
            exit={{ opacity: 0, transition: { duration: 0.08 } }}
            transition={softSpring}
          >
            <Suspense fallback={null}>
              <Screen />
            </Suspense>
          </motion.div>
        </AnimatePresence>
      </main>
      <Dock current={view} onSelect={setView} />
      <YoureSet />
      <AnimatePresence>
        {dropping ? (
          <motion.div
            className="pointer-events-none fixed inset-3 z-50 grid place-items-center rounded-[28px] border-2 border-dashed border-ink/40 bg-bg/85 liquid:glass-panel"
            initial={{ opacity: 0, scale: 0.985 }}
            animate={{ opacity: 1, scale: 1 }}
            exit={{ opacity: 0 }}
            transition={{ duration: 0.15 }}
          >
            <div className="display text-[26px]">{canDrop ? `Drop to send to ${phoneName}` : 'Connect your phone to send files'}</div>
          </motion.div>
        ) : null}
      </AnimatePresence>
    </div>
    </NavContext.Provider>
  )
}

/**
 * Title bar row: drag area on macOS, phone status and the deep mode line.
 * Home's phone card says both, so on Home the row is only the drag area,
 * except deep mode while the phone is away: Home shows it only while connected.
 */
function Header({ home }: { home: boolean }) {
  const now = useNow(15_000)
  const mac = useSnapshotPart((s) => s.os === 'darwin')
  const deep = useSnapshotPart((s) => (s.phone?.deep?.active ? s.phone.deep : null))
  // Slices: the header renders again for what it shows, not for every transfer tick or notification.
  const hasPhone = useSnapshotPart((s) => !!s.phone)
  const name = useSnapshotPart((s) => s.phone?.name)
  const connected = useSnapshotPart((s) => !!s.phone?.connected)
  const path = useSnapshotPart((s) => s.phone?.path ?? null)
  const device = useSnapshotPart((s) => s.phone?.device ?? null)
  const profile = useSnapshotPart((s) => s.phone?.profile ?? null)
  // With several phones the name is where to pick one, so it shows on Home too.
  const several = useSnapshotPart((s) => s.phones.length > 1)
  const left = deep?.endsAt ? Math.max(0, Math.ceil((deep.endsAt - now) / 60_000)) : null
  return (
    <header className={`drag flex shrink-0 items-center gap-3 pr-5 text-[12.5px] text-ink/55 ${mac ? 'h-[52px] pl-[88px]' : 'h-11 pl-6'}`}>
      <div className="flex min-w-0 flex-1 items-center gap-2">
        {deep && (!home || !connected) ? (
          <motion.span initial={{ opacity: 0 }} animate={{ opacity: 1 }} className="truncate text-ink/80 liquid:glass liquid:rounded-full liquid:px-3 liquid:py-1.5">
            Deep mode{deep.goal ? `: ${deep.goal}` : ''}
            {left !== null ? `, ${left} min left` : ''}
          </motion.span>
        ) : null}
      </div>
      {hasPhone && (!home || several) ? (
        <PhoneChip connected={connected} several={several}>
          {name}
          {connected ? `, ${pathLabel(path)}` : ', away'}
          {connected && device ? `, ${device.battery}%${device.charging ? ' charging' : ''}` : ''}
          {profile ? `, ${profile.name}` : ''}
        </PhoneChip>
      ) : null}
    </header>
  )
}

/** The phone in the title bar. With several phones paired it opens a menu to pick the one CalmOS acts on. */
function PhoneChip({ connected, several, children }: { connected: boolean; several: boolean; children: ReactNode }) {
  const [open, setOpen] = useState(false)
  const box = useRef<HTMLDivElement>(null)
  useEffect(() => {
    if (!open) return
    const outside = (event: PointerEvent) => {
      if (!box.current?.contains(event.target as Node)) setOpen(false)
    }
    const escape = (event: KeyboardEvent) => {
      if (event.key === 'Escape') setOpen(false)
    }
    document.addEventListener('pointerdown', outside)
    document.addEventListener('keydown', escape)
    return () => {
      document.removeEventListener('pointerdown', outside)
      document.removeEventListener('keydown', escape)
    }
  }, [open])
  const look = 'flex shrink-0 items-center gap-2 liquid:glass liquid:rounded-full liquid:py-1.5 liquid:pl-2.5 liquid:pr-3 liquid:text-ink/70'
  const status = (
    <>
      <span className={`h-1.5 w-1.5 shrink-0 rounded-full ${connected ? 'bg-ink' : 'bg-ink/30'}`} />
      <span className="truncate">{children}</span>
    </>
  )
  if (!several) return <div className={look}>{status}</div>
  return (
    <div ref={box} className="no-drag relative min-w-0">
      <button aria-haspopup="menu" aria-expanded={open} onClick={() => setOpen((was) => !was)} className={`${look} min-w-0 rounded-full transition-colors hover:text-ink`}>
        {status}
        <Icon icon={ArrowDown01Icon} size={12} className="shrink-0 opacity-60" />
      </button>
      <AnimatePresence>{open ? <PhonePicker onPicked={() => setOpen(false)} /> : null}</AnimatePresence>
    </div>
  )
}

/** Each paired phone; picking one makes it the phone that Send clipboard, Find my phone and the phone screen use. */
function PhonePicker({ onPicked }: { onPicked: () => void }) {
  const phones = useSnapshotPart((s) => s.phones)
  const current = useSnapshotPart((s) => s.phone?.id ?? null)
  const choices = phoneChoices(phones, current)
  return (
    <motion.div
      role="menu"
      initial={{ opacity: 0, scale: 0.96 }}
      animate={{ opacity: 1, scale: 1 }}
      exit={{ opacity: 0, transition: { duration: 0.08 } }}
      transition={spring}
      style={{ transformOrigin: 'top right' }}
      className="absolute right-0 top-full z-50 mt-2 min-w-[220px] max-w-[300px] rounded-[16px] p-1.5 text-[13.5px] text-ink [background:color-mix(in_srgb,var(--ink)_9%,var(--bg))] shadow-[0_0_0_1px_color-mix(in_srgb,var(--ink)_8%,transparent),0_14px_40px_rgb(0_0_0/0.4)] liquid:glass-panel"
    >
      {choices.map((choice) => (
        <button
          key={choice.id}
          role="menuitemradio"
          aria-checked={choice.checked}
          onClick={() => {
            if (!choice.checked) void calm.invoke('setSettings', { phoneChoice: choice.id })
            onPicked()
          }}
          className="flex h-9 w-full items-center gap-2.5 rounded-[10px] px-3 text-left outline-none hover:bg-ink/[0.09] focus-visible:bg-ink/[0.09]"
        >
          <span className="min-w-0 flex-1 truncate">{choice.label}</span>
          {choice.checked ? <Icon icon={Tick02Icon} size={15} className="shrink-0 text-ink/70" /> : <span className="shrink-0 text-[12.5px] text-ink/50">Use this phone</span>}
        </button>
      ))}
    </motion.div>
  )
}
