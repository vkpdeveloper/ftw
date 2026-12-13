import { AnimatePresence, motion } from 'motion/react'
import { lazy, memo, Suspense, useEffect, useState, type DragEvent } from 'react'
import type { View } from '../shared/bridge'
import { calm, usePush, useSnapshotPart, useNow } from './lib/calm'
import { pathLabel, sendingLine } from './lib/format'
import { NavContext } from './lib/nav'
import { Dock } from './ui/Dock'
import { softSpring, ToastHost, useToast } from './ui/kit'
import { TooltipProvider } from './ui/Tooltip'
import { Home } from './views/Home'
import { focusNotif, Notifications } from './views/Notifications'
import { Messages, textBack } from './views/Messages'
import { Calls } from './views/Calls'
import { Photos } from './views/Photos'
import { Files } from './views/Files'
import { Apps } from './views/Apps'
import { Lists } from './views/Lists'
import { Time } from './views/Time'
import { Settings } from './views/Settings'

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
  const [dropping, setDropping] = useState(false)
  const paired = useSnapshotPart((s) => s.phones.length > 0)
  const canDrop = useSnapshotPart((s) => !!s.phone?.connected && s.phone.features.includes('files'))
  const phoneName = useSnapshotPart((s) => s.phone?.name)
  const toast = useToast()
  usePush((event) => {
    if (event.type === 'navigate') setView(event.view)
    if (event.type === 'notifFocus') {
      focusNotif(event.key)
      setView('notifications')
    }
    if (event.type === 'compose') {
      textBack(event.address, event.name)
      setView('messages')
    }
    if (event.type === 'otp') toast(`${event.code} copied, from ${event.appName}`)
  })
  useEffect(() => {
    void calm.invoke('track', view)
  }, [view])
  // With no phone paired, phone-only views (dimmed in the dock) fall back to Home.
  useEffect(() => {
    if (!paired && view !== 'settings' && view !== 'time' && view !== 'home') setView('home')
  }, [paired, view])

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
            key={view}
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
      {hasPhone && !home ? (
        <div className="flex shrink-0 items-center gap-2 liquid:glass liquid:rounded-full liquid:py-1.5 liquid:pl-2.5 liquid:pr-3 liquid:text-ink/70">
          <span className={`h-1.5 w-1.5 rounded-full ${connected ? 'bg-ink' : 'bg-ink/30'}`} />
          <span className="truncate">
            {name}
            {connected ? `, ${pathLabel(path)}` : ', away'}
            {connected && device ? `, ${device.battery}%${device.charging ? ' charging' : ''}` : ''}
            {profile ? `, ${profile.name}` : ''}
          </span>
        </div>
      ) : null}
    </header>
  )
}
