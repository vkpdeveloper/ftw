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
  SmartPhone01Icon,
  TaskDone01Icon,
} from '@hugeicons/core-free-icons'
import type { IconSvgElement } from '@hugeicons/react'
import { motion } from 'motion/react'
import { useEffect, useState, type FocusEvent, type ReactNode } from 'react'
import type { View } from '../../shared/bridge'
import { hasNewNotifs } from '../../shared/notifseen'
import { isUnread } from '../../shared/readstate'
import { pageAccelerator } from '../../shared/appmenu'
import { hiddenViews } from '../../shared/buildshares'
import { dockItems, dockLabels, dockTip, offLabel, SETTINGS_ITEM, type DockItem } from '../../shared/dock'
import { useUnshared } from '../lib/buildshares'
import { calm, useHasFeature, useSnapshotPart } from '../lib/calm'
import { markNotifsSeen, useNotifsSeenAt } from '../lib/notifseen'
import { THREADS, useThreads } from '../lib/reads'
import { shortcutText } from '../lib/shortcut'
import { ContextMenu, ContextMenuContent, ContextMenuItem, ContextMenuTrigger } from './ContextMenu'
import { Icon, Keys, ScrollEdge, spring } from './kit'

const ICONS: Partial<Record<View, IconSvgElement>> = {
  home: Plant01Icon,
  notifications: InboxIcon,
  messages: Message01Icon,
  calls: Call02Icon,
  photos: Image01Icon,
  files: Folder01Icon,
  apps: DashboardSquare01Icon,
  lists: TaskDone01Icon,
  time: Clock01Icon,
}

const TIP =
  'pointer-events-none absolute -top-9 z-10 whitespace-nowrap rounded-full bg-ink px-3 py-1 text-[12px] text-bg liquid:bg-[var(--glass-fill-strong)] liquid:text-ink liquid:glass-rim'

/** The window's width, kept up to date. */
function useWindowWidth() {
  const [width, setWidth] = useState(() => window.innerWidth)
  useEffect(() => {
    const onResize = () => setWidth(window.innerWidth)
    window.addEventListener('resize', onResize)
    return () => window.removeEventListener('resize', onResize)
  }, [])
  return width
}

/**
 * Which dock button shows its tooltip: the one under the pointer, or the one
 * reached with the keyboard, so a label is never hover-only.
 */
function useTips() {
  const [tip, setTip] = useState<string | null>(null)
  const props = (id: string) => ({
    onMouseEnter: () => setTip(id),
    onMouseLeave: () => setTip((t) => (t === id ? null : t)),
    onFocus: (event: FocusEvent<HTMLElement>) => {
      if (event.currentTarget.matches(':focus-visible')) setTip(id)
    },
    onBlur: () => setTip((t) => (t === id ? null : t)),
  })
  return { tip, props }
}

function Tip({ children }: { children: ReactNode }) {
  return (
    <motion.span aria-hidden initial={{ opacity: 0, y: 4 }} animate={{ opacity: 1, y: 0 }} transition={{ duration: 0.12 }} className={TIP}>
      {children}
    </motion.span>
  )
}

/**
 * The phone's dock, laid flat. Left: the Search or ask pill (opens the bar;
 * its right-click menu opens Assistant) and the phone screen button. Middle:
 * the pages on Cmd 1 to 9, whose selection bubble springs between them, named
 * under their icons on a wide window. Right: Settings.
 */
export function Dock({ current, onSelect }: { current: View; onSelect: (view: View) => void }) {
  const { tip, props: tipProps } = useTips()
  const wide = dockLabels(useWindowWidth())
  // The dot marks notifications that came since the page was last open, not everything in the phone's shade.
  const notifs = useSnapshotPart((s) => s.phone?.notifications)
  const seenAt = useNotifsSeenAt()
  const onNotifs = current === 'notifications'
  useEffect(() => {
    if (onNotifs) markNotifsSeen(notifs ?? [])
  }, [onNotifs, notifs])
  const newNotifs = !onNotifs && hasNewNotifs(notifs ?? [], seenAt)
  const shortcut = useSnapshotPart((s) => s.shortcuts.ask.accelerator)
  const paired = useSnapshotPart((s) => s.phones.length > 0)
  // Same request, cache and read marks as the Messages page, so the dot and the list agree.
  const [threads] = useThreads(useHasFeature('sms') ? THREADS : null)
  const unreadTexts = threads.state === 'ready' && threads.data.threads.some(isUnread)
  // Pages this phone's build can't fill at all (Messages and Files on the Play build) leave the dock.
  const items = dockItems(hiddenViews(useUnshared()), paired)
  const keys = (accelerator: string) => shortcutText(accelerator)
  const assistantKeys = pageAccelerator('chats')
  return (
    <div className="pointer-events-none fixed inset-x-0 bottom-0 z-30 flex justify-center bg-linear-to-t from-bg from-45% to-transparent px-4 pb-3 pt-8 liquid:bg-none">
      <ScrollEdge />
      <div className="pointer-events-auto relative flex items-center gap-2.5">
        <ContextMenu>
          <ContextMenuTrigger asChild>
            <button
              onClick={() => void calm.invoke('openBar')}
              disabled={!paired}
              aria-label="Search or ask"
              className="dock-surface flex h-[52px] shrink-0 items-center gap-2.5 rounded-full pl-5 pr-4 text-left transition-opacity hover:opacity-90 disabled:opacity-50 max-[920px]:w-[52px] max-[920px]:justify-center max-[920px]:p-0"
            >
              <Icon icon={AiBrain01Icon} size={20} className="text-ink/60" />
              <span className="whitespace-nowrap text-[14px] text-muted max-[920px]:hidden">Search or ask</span>
              {shortcut ? (
                <span className="pl-2 max-[920px]:hidden">
                  <Keys accelerator={shortcut} quiet />
                </span>
              ) : null}
            </button>
          </ContextMenuTrigger>
          <ContextMenuContent>
            <ContextMenuItem leading={<Icon icon={AiBrain01Icon} size={16} />} onSelect={() => onSelect('chats')}>
              <span className="flex items-center justify-between gap-3">
                Open Assistant
                {assistantKeys ? <span className="text-muted">{keys(assistantKeys)}</span> : null}
              </span>
            </ContextMenuItem>
          </ContextMenuContent>
        </ContextMenu>
        <ScreenButton tip={tip} tipProps={tipProps} />
        <nav className="dock-surface flex h-[52px] items-center gap-0.5 rounded-full px-1" aria-label="Pages">
          {items.map((item) => (
            <PageButton
              key={item.view}
              item={item}
              icon={ICONS[item.view] ?? Plant01Icon}
              selected={item.view === current}
              wide={wide}
              dot={(item.view === 'notifications' && newNotifs) || (item.view === 'messages' && unreadTexts)}
              tip={tip === item.view ? dockTip(item, keys) : null}
              tipProps={tipProps(item.view)}
              // Dimmed until a phone is paired; a click opens pairing, on Home.
              onClick={() => onSelect(item.off ? 'home' : item.view)}
            />
          ))}
        </nav>
        <button
          aria-label={SETTINGS_ITEM.label}
          aria-current={current === 'settings' ? 'page' : undefined}
          onClick={() => onSelect('settings')}
          {...tipProps('settings')}
          className="dock-surface relative grid h-[52px] w-[52px] shrink-0 place-items-center rounded-full"
        >
          {current === 'settings' ? <motion.span layoutId="dock-bubble" className="absolute inset-1 rounded-full bg-surface-strong liquid:glass-rim" transition={spring} /> : null}
          <motion.span className="relative" animate={{ opacity: current === 'settings' ? 1 : 0.6 }} whileTap={{ scale: 0.86 }} transition={spring}>
            <Icon icon={Settings02Icon} size={21} />
          </motion.span>
          {tip === 'settings' ? <Tip>{dockTip(SETTINGS_ITEM, keys)}</Tip> : null}
        </button>
      </div>
    </div>
  )
}

/** One page in the main pill: a plain button marked as the current page while it shows. */
function PageButton({
  item,
  icon,
  selected,
  wide,
  dot,
  tip,
  tipProps,
  onClick,
}: {
  item: DockItem
  icon: IconSvgElement
  selected: boolean
  wide: boolean
  dot: boolean
  tip: string | null
  tipProps: ReturnType<ReturnType<typeof useTips>['props']>
  onClick: () => void
}) {
  return (
    <button
      aria-current={selected ? 'page' : undefined}
      aria-label={item.off ? offLabel(item.label) : wide ? undefined : item.label}
      onClick={onClick}
      {...tipProps}
      className={`relative h-11 rounded-full ${wide ? 'flex min-w-[60px] flex-col items-center justify-center gap-[3px] px-2' : 'grid w-11 place-items-center'}`}
    >
      {selected ? <motion.span layoutId="dock-bubble" className="absolute inset-0 rounded-full bg-surface-strong liquid:glass-rim" transition={spring} /> : null}
      <motion.span
        className="relative flex flex-col items-center gap-[3px]"
        animate={{ opacity: selected ? 1 : item.off ? 0.25 : 0.6, scale: selected ? 1 : 0.94 }}
        whileTap={{ scale: 0.86 }}
        transition={spring}
      >
        <Icon icon={icon} size={wide ? 18 : 21} />
        {wide ? <span className="whitespace-nowrap text-[10.5px] leading-none">{item.label}</span> : null}
      </motion.span>
      {dot ? <span className={`absolute top-2 h-1.5 w-1.5 rounded-full bg-ink ${wide ? 'right-3' : 'right-2'}`} /> : null}
      {tip ? <Tip>{tip}</Tip> : null}
    </button>
  )
}

/**
 * The phone screen, beside the Ask pill: opens the window, or brings it to
 * the front. Shown while the phone can share its screen or the window is
 * open; a red dot while it records.
 */
function ScreenButton({ tip, tipProps }: { tip: string | null; tipProps: ReturnType<typeof useTips>['props'] }) {
  const canShow = useHasFeature('screen')
  const open = useSnapshotPart((s) => s.mirror.open)
  const recording = useSnapshotPart((s) => s.mirror.recordingSince !== null)
  const chord = useSnapshotPart((s) => (s.shortcuts.showScreen.on ? s.shortcuts.showScreen.accelerator : ''))
  if (!canShow && !open) return null
  const label = open ? 'Bring phone screen to front' : 'Show phone screen'
  return (
    <button
      aria-label={recording ? `${label}, recording` : label}
      onClick={() => void calm.invoke('openMirror')}
      {...tipProps('screen')}
      className="dock-surface relative grid h-[52px] w-[52px] shrink-0 place-items-center rounded-full transition-opacity hover:opacity-90"
    >
      <Icon icon={SmartPhone01Icon} size={20} className={open ? '' : 'text-ink/60'} />
      {recording ? <span className="absolute right-3 top-3 h-2 w-2 rounded-full bg-[#ff5a50]" /> : null}
      {tip === 'screen' ? <Tip>{chord ? `${label} ${shortcutText(chord)}` : label}</Tip> : null}
    </button>
  )
}
