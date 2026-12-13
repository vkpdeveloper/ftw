import {
  Call02Icon,
  Clock01Icon,
  DashboardSquare01Icon,
  Folder01Icon,
  Image01Icon,
  InboxIcon,
  Message01Icon,
  Plant01Icon,
  AiBrain01Icon,
  Settings02Icon,
  TaskDone01Icon,
} from '@hugeicons/core-free-icons'
import type { IconSvgElement } from '@hugeicons/react'
import { motion } from 'motion/react'
import { useEffect, useState } from 'react'
import type { View } from '../../shared/bridge'
import { hasNewNotifs } from '../../shared/notifseen'
import { isUnread } from '../../shared/readstate'
import { pageAccelerator } from '../../shared/appmenu'
import { hiddenViews } from '../../shared/buildshares'
import { useUnshared } from '../lib/buildshares'
import { calm, useHasFeature, useSnapshotPart } from '../lib/calm'
import { markNotifsSeen, useNotifsSeenAt } from '../lib/notifseen'
import { THREADS, useThreads } from '../lib/reads'
import { shortcutText } from '../lib/shortcut'
import { Icon, Keys, ScrollEdge, spring } from './kit'

export const VIEWS: { view: View; icon: IconSvgElement; label: string }[] = [
  { view: 'home', icon: Plant01Icon, label: 'Home' },
  { view: 'notifications', icon: InboxIcon, label: 'Notifications' },
  { view: 'messages', icon: Message01Icon, label: 'Messages' },
  { view: 'calls', icon: Call02Icon, label: 'Calls' },
  { view: 'photos', icon: Image01Icon, label: 'Photos' },
  { view: 'files', icon: Folder01Icon, label: 'Phone files' },
  { view: 'apps', icon: DashboardSquare01Icon, label: 'Apps' },
  { view: 'lists', icon: TaskDone01Icon, label: 'Lists' },
  { view: 'chats', icon: AiBrain01Icon, label: 'Assistant' },
  { view: 'time', icon: Clock01Icon, label: 'Screen time' },
  { view: 'settings', icon: Settings02Icon, label: 'Settings' },
]

/** Views that work before any phone is paired. */
const WITHOUT_PHONE = new Set<View>(['home', 'time', 'settings'])

/**
 * The phone's dock, laid flat: a Search or ask pill (opens the bar) and a
 * pill of view buttons whose selection bubble springs between them.
 */
export function Dock({ current, onSelect }: { current: View; onSelect: (view: View) => void }) {
  const [hover, setHover] = useState<View | null>(null)
  // The dot marks notifications that came since the page was last open, not everything in the phone's shade.
  const notifs = useSnapshotPart((s) => s.phone?.notifications)
  const seenAt = useNotifsSeenAt()
  const onNotifs = current === 'notifications'
  useEffect(() => {
    if (onNotifs) markNotifsSeen(notifs ?? [])
  }, [onNotifs, notifs])
  const newNotifs = !onNotifs && hasNewNotifs(notifs ?? [], seenAt)
  const shortcut = useSnapshotPart((s) => s.shortcuts.ask.accelerator)
  const noPhone = useSnapshotPart((s) => !s.phones.length)
  // Same request, cache and read marks as the Messages page, so the dot and the list agree.
  const [threads] = useThreads(useHasFeature('sms') ? THREADS : null)
  const unreadTexts = threads.state === 'ready' && threads.data.threads.some(isUnread)
  // Pages this phone's build can't fill at all (Messages and Files on the Play build) leave the dock.
  const hidden = hiddenViews(useUnshared())
  return (
    <div className="pointer-events-none fixed inset-x-0 bottom-0 z-30 flex justify-center bg-linear-to-t from-bg from-45% to-transparent px-4 pb-3 pt-8 liquid:bg-none">
      <ScrollEdge />
      <div className="pointer-events-auto relative flex items-center gap-2.5">
        <button
          onClick={() => void calm.invoke('openBar')}
          disabled={noPhone}
          aria-label="Search or ask"
          className="dock-surface flex h-[52px] shrink-0 items-center gap-2.5 rounded-full pl-5 pr-4 text-left transition-opacity hover:opacity-90 disabled:opacity-50 max-[920px]:w-[52px] max-[920px]:justify-center max-[920px]:p-0"
        >
          <Icon icon={AiBrain01Icon} size={20} className="text-ink/60" />
          <span className="whitespace-nowrap text-[14px] text-ink/55 max-[920px]:hidden">Search or ask</span>
          {shortcut ? (
            <span className="pl-2 max-[920px]:hidden">
              <Keys accelerator={shortcut} quiet />
            </span>
          ) : null}
        </button>
        <nav className="dock-surface flex h-[52px] items-center gap-0.5 rounded-full px-1" aria-label="Views">
          {VIEWS.filter((item) => !hidden.includes(item.view)).map((item) => {
            const selected = item.view === current
            const off = noPhone && !WITHOUT_PHONE.has(item.view)
            // The tooltip names the page with the key that opens it: "Messages ⌘3".
            const keys = pageAccelerator(item.view)
            return (
              <button
                key={item.view}
                role="tab"
                aria-selected={selected}
                aria-label={off ? `${item.label}: pair a phone to use` : item.label}
                // Dimmed until a phone is paired; a click opens pairing, on Home.
                onClick={() => onSelect(off ? 'home' : item.view)}
                onMouseEnter={() => setHover(item.view)}
                onMouseLeave={() => setHover((h) => (h === item.view ? null : h))}
                className="relative grid h-11 w-11 place-items-center rounded-full"
              >
                {selected ? <motion.span layoutId="dock-bubble" className="absolute inset-0 rounded-full bg-surface-strong liquid:glass-rim" transition={spring} /> : null}
                <motion.span
                  className="relative"
                  animate={{ opacity: selected ? 1 : off ? 0.25 : 0.6, scale: selected ? 1 : 0.94 }}
                  whileTap={{ scale: 0.86 }}
                  transition={spring}
                >
                  <Icon icon={item.icon} size={21} />
                </motion.span>
                {(item.view === 'notifications' && newNotifs) || (item.view === 'messages' && unreadTexts) ? (
                  <span className="absolute right-2 top-2 h-1.5 w-1.5 rounded-full bg-ink" />
                ) : null}
                {hover === item.view ? (
                  <motion.span
                    initial={{ opacity: 0, y: 4 }}
                    animate={{ opacity: 1, y: 0 }}
                    transition={{ duration: 0.12 }}
                    className="pointer-events-none absolute -top-9 whitespace-nowrap rounded-full bg-ink px-3 py-1 text-[12px] text-bg liquid:bg-[var(--glass-fill-strong)] liquid:text-ink liquid:glass-rim"
                  >
                    {off ? `${item.label}: pair a phone to use` : keys ? `${item.label} ${shortcutText(keys)}` : item.label}
                  </motion.span>
                ) : null}
              </button>
            )
          })}
        </nav>
      </div>
    </div>
  )
}
