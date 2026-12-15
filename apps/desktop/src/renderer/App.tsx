import { AnimatePresence, motion } from 'motion/react'
import { lazy, memo, Suspense, useEffect, useState, type DragEvent } from 'react'
import type { View } from '../shared/bridge'
import { isFindKey } from '../shared/listkeys'
import { WITHOUT_PHONE } from '../shared/dock'
import { phonePillText } from '../shared/home'
import { landOn } from '../shared/buildshares'
import { useUnshared } from './lib/buildshares'
import { calm, usePush, useSnapshotPart, useNow } from './lib/calm'
import { pathLabel, sendingLine } from './lib/format'
import { firstPage, keepPage } from './lib/lastpage'
import { NavContext, openChatNext } from './lib/nav'
import { Dock } from './ui/Dock'
import { Empty, focusFind, Pill, softSpring, ToastHost, useToast } from './ui/kit'
import { PageFrame } from './ui/PageFrame'
import { PhonePill } from './ui/PhonePanel'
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
import { PairAsked, YoureSet } from './views/Pairing'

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
  // It opens on the page left last time (NV-9), or the one its address asks for.
  const [view, setView] = useState<View>(firstPage)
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
    keepPage(view)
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
    if (!paired && !WITHOUT_PHONE.has(view)) setView('home')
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
            <PageFrame fallback={(retry) => <PageProblem onRetry={retry} />}>
              <Suspense fallback={null}>
                <Screen />
              </Suspense>
            </PageFrame>
          </motion.div>
        </AnimatePresence>
      </main>
      <Dock current={view} onSelect={setView} />
      <YoureSet />
      <PairAsked />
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

/** What a page that threw shows in its place: never a blank window. */
function PageProblem({ onRetry }: { onRetry: () => void }) {
  return (
    <div className="scroll h-full px-6 pb-32 pt-2">
      <Empty title="This page hit a problem" body="The rest of CalmOS still works. Try again, or open another page." action={<Pill onClick={onRetry}>Try again</Pill>} />
    </div>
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
    <header className={`drag flex shrink-0 items-center gap-3 pr-5 text-[12.5px] text-muted ${mac ? 'h-[52px] pl-[88px]' : 'h-11 pl-6'}`}>
      <div className="flex min-w-0 flex-1 items-center gap-2">
        {deep && (!home || !connected) ? (
          <motion.span initial={{ opacity: 0 }} animate={{ opacity: 1 }} className="truncate text-ink/80 liquid:glass liquid:rounded-full liquid:px-3 liquid:py-1.5">
            Deep mode{deep.goal ? `: ${deep.goal}` : ''}
            {left !== null ? `, ${left} min left` : ''}
          </motion.span>
        ) : null}
      </div>
      {hasPhone && name && (!home || several) ? (
        <PhonePill connected={connected} text={phonePillText({ name, connected, path, device, profile: profile?.name ?? null })} />
      ) : null}
    </header>
  )
}
