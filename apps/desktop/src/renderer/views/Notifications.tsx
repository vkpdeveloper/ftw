import { ArrowUp02Icon, Cancel01Icon } from '@hugeicons/core-free-icons'
import { AnimatePresence } from 'motion/react'
import { useEffect, useRef, useState, useSyncExternalStore, type MutableRefObject, type ReactNode } from 'react'
import { enterAction, keyAfter, stepKey } from '../../shared/listkeys'
import type { Notif } from '../../shared/protocol'
import { counterpartOf, groupByApp, linkIn, quickReplies, rich, type OpenWhere, type RichAction } from '../../shared/richnotif'
import { calm, clock, request, useNow, useSnapshotPart } from '../lib/calm'
import { ACTION_TOAST_MS, AwayNote, Empty, Page, PhoneImage, Pill, PillField, RoundButton, Rise, scrollMotion, Segmented, useToast } from '../ui/kit'
import { ContextMenu, ContextMenuContent, ContextMenuItem, ContextMenuTrigger } from '../ui/ContextMenu'
import { Conversation, leadPicture, NotifAvatar, NotifButtons, NotifPicture, NotifProgress } from '../ui/RichNotif'
import { NotifHistory, searchHistory } from './NotifHistory'
import { usePhoneFail } from '../lib/fail'
import { HeldReply, replySend, useHeld } from '../ui/Held'

type Tab = 'now' | 'history'
/** Which list shows, kept while the page is left and opened again. */
let lastTab: Tab = 'now'

/** The notification the page should show: picked in the tray's Recent notifications. */
let focusKey: string | null = null
/** The notification whose reply field opens with it: Reply to the latest notification. */
let replyKey: string | null = null
let focusTimer: ReturnType<typeof setTimeout> | undefined
const focusListeners = new Set<() => void>()
/** Marks [key] for a moment, on the Now list; with [reply], opens its reply field too. */
export function focusNotif(key: string | null, reply = false) {
  clearTimeout(focusTimer)
  focusKey = key
  replyKey = reply ? key : null
  if (key) {
    lastTab = 'now'
    focusTimer = setTimeout(() => focusNotif(null), 3000)
  }
  for (const listener of focusListeners) listener()
}
/** Cmd F asks for History, with its search field focused; the bar asks for it searching [text]. Counted, so each ask switches once. */
let historyAsks = 0
const historyListeners = new Set<() => void>()
export function showHistory(text?: string) {
  lastTab = 'history'
  if (text !== undefined) searchHistory(text)
  historyAsks++
  for (const listener of historyListeners) listener()
}
function useHistoryAsks() {
  return useSyncExternalStore(
    (listener) => {
      historyListeners.add(listener)
      return () => historyListeners.delete(listener)
    },
    () => historyAsks,
  )
}

/** Clearing more than this many gets a longer Undo. */
const MANY = 10
const MANY_UNDO_MS = 6000

function useFocusKey() {
  return useSyncExternalStore(
    (listener) => {
      focusListeners.add(listener)
      return () => focusListeners.delete(listener)
    },
    () => focusKey,
  )
}

/**
 * Dismissals wait out the Undo toast before reaching the phone, which can't
 * bring a cleared notification back. Kept outside the view so leaving the
 * page does not lose or cancel them.
 */
const pending = new Map<string, ReturnType<typeof setTimeout>>()

function useDismiss() {
  const toast = useToast()
  const [hidden, setHidden] = useState(() => new Set(pending.keys()))
  const show = (keys: string[]) => {
    for (const key of keys) {
      clearTimeout(pending.get(key))
      pending.delete(key)
    }
    setHidden(new Set(pending.keys()))
  }
  return {
    hidden,
    dismiss: (keys: string[], text: string) => {
      const wait = keys.length > MANY ? MANY_UNDO_MS : ACTION_TOAST_MS
      for (const key of keys) {
        pending.set(
          key,
          setTimeout(() => {
            pending.delete(key)
            void calm.invoke('event', 'notif.dismiss', { key })
          }, wait),
        )
      }
      setHidden(new Set(pending.keys()))
      toast(text, { label: 'Undo', run: () => show(keys), ms: wait })
    },
  }
}

export function Notifications() {
  const [tab, setTab] = useState<Tab>(lastTab)
  const focused = useFocusKey()
  useEffect(() => {
    if (focused) setTab('now')
  }, [focused])
  const asks = useHistoryAsks()
  const asked = useRef(asks)
  useEffect(() => {
    if (asks === asked.current) return
    asked.current = asks
    setTab('history')
  }, [asks])
  lastTab = tab
  const tabs = (
    <div className="w-[190px]">
      <Segmented
        options={[
          { value: 'now', label: 'On phone' },
          { value: 'history', label: 'History' },
        ]}
        value={tab}
        onChange={setTab}
      />
    </div>
  )
  if (tab === 'history') {
    return (
      <Page title="Notifications" trailing={tabs}>
        <NotifHistory />
      </Page>
    )
  }
  return <Live tabs={tabs} />
}

/** What the phone shows right now. */
function Live({ tabs }: { tabs: ReactNode }) {
  const notifications = useSnapshotPart((s) => s.phone?.notifications)
  const connected = useSnapshotPart((s) => !!s.phone?.connected)
  useNow(30_000)
  const { hidden, dismiss } = useDismiss()
  const focusKey = useFocusKey()
  const items = (notifications ?? []).filter((item) => !hidden.has(item.key))
  const clearAll = () =>
    dismiss(items.map((item) => item.key), items.length === 1 ? `Dismissed ${items[0].appName} on the phone` : `Cleared ${items.length} notifications on the phone`)
  const groups = groupByApp(items)

  // The keyboard: arrows pick a notification, Enter opens it, Delete dismisses it, Escape lets go.
  const [picked, setPicked] = useState<string | null>(null)
  const enters = useRef(new Map<string, () => void>())
  const order = groups.flatMap((group) => group.items.map((item) => item.key))
  // Set up again on every render, so it always sees the list as drawn.
  useEffect(() => {
    const onKey = (event: KeyboardEvent) => {
      if (event.defaultPrevented || event.metaKey || event.ctrlKey || event.altKey) return
      const target = event.target as HTMLElement | null
      if (target?.closest('input, textarea, select, [contenteditable="true"], [role="menu"]')) return
      if (event.key === 'ArrowDown' || event.key === 'ArrowUp') {
        event.preventDefault()
        // A button keeps focus after a click (a dock icon, a pill); let go of it so Enter reaches the list.
        if (target instanceof HTMLElement && target !== document.body) target.blur()
        setPicked(stepKey(order, picked, event.key === 'ArrowDown' ? 1 : -1))
      } else if (event.key === 'Escape') {
        setPicked(null)
      } else if (!picked || !order.includes(picked)) {
        return
      } else if (event.key === 'Enter' && !target?.closest('button, a')) {
        event.preventDefault()
        enters.current.get(picked)?.()
      } else if ((event.key === 'Delete' || event.key === 'Backspace') && connected) {
        event.preventDefault()
        const item = items.find((i) => i.key === picked)
        setPicked(keyAfter(order, picked))
        dismiss([picked], `Dismissed ${item?.appName ?? 'notification'}`)
      }
    }
    window.addEventListener('keydown', onKey)
    return () => window.removeEventListener('keydown', onKey)
  })
  return (
    <Page
      title="Notifications"
      trailing={
        <div className="flex items-center gap-2">
          {connected && items.length ? (
            <Pill onClick={clearAll} title="Clears them on your phone too">
              Clear all on phone
            </Pill>
          ) : null}
          {tabs}
        </div>
      }
    >
      <AwayNote />
      {!items.length ? (
        <Empty title="Nothing on your phone right now" />
      ) : (
        <div className="flex flex-col gap-2.5 pt-2">
          <AnimatePresence initial={false}>
            {groups.flatMap((group) =>
              group.items.map((item, index) => (
                <Rise key={item.key} index={index}>
                  {/* An app with several notifications reads as one stack: the first carries the name, the rest tuck under it. */}
                  <Item
                    item={item}
                    focused={item.key === focusKey}
                    picked={item.key === picked}
                    enters={enters}
                    stacked={index > 0}
                    away={!connected}
                    onDismiss={() => dismiss([item.key], `Dismissed ${item.appName}`)}
                    onDismissApp={group.items.length > 1 && index === 0 ? () => dismiss(group.items.map((i) => i.key), `Cleared ${group.items.length} from ${item.appName}`) : undefined}
                  />
                </Rise>
              )),
            )}
          </AnimatePresence>
        </div>
      )}
    </Page>
  )
}

function Item({
  item,
  focused = false,
  picked = false,
  enters,
  stacked,
  away,
  onDismiss,
  onDismissApp,
}: {
  item: Notif
  /** Picked in the tray: scrolled into view and marked for a moment. */
  focused?: boolean
  /** Picked with the arrow keys: marked, and kept in view. */
  picked?: boolean
  /** Where it leaves what Enter does on it, for the page's keyboard. */
  enters: MutableRefObject<Map<string, () => void>>
  stacked: boolean
  away: boolean
  onDismiss: () => void
  onDismissApp?: () => void
}) {
  const toast = useToast()
  const phoneId = useSnapshotPart((s) => s.phone?.id)
  const phoneName = useSnapshotPart((s) => s.phone?.name)
  const features = useSnapshotPart((s) => s.phone?.features)
  const pictures = useSnapshotPart((s) => s.settings.notifPictures !== false)
  const [replying, setReplying] = useState(false)
  const [text, setText] = useState('')
  const [sending, setSending] = useState(false)
  const box = useRef<HTMLDivElement>(null)
  useEffect(() => {
    if (!focused) return
    box.current?.scrollIntoView({ block: 'center', behavior: scrollMotion() })
    if (replyKey === item.key && item.canReply) {
      replyKey = null
      setReplying(true)
    }
  }, [focused])
  useEffect(() => {
    if (picked) box.current?.scrollIntoView({ block: 'nearest', behavior: scrollMotion() })
  }, [picked])
  const muted = useSnapshotPart((s) => Object.hasOwn(s.settings.bannerMuted ?? {}, item.pkg))
  const mute = (on: boolean) => {
    void calm.invoke('muteBanners', item.pkg, item.appName, on)
    toast(on ? `Banners from ${item.appName} stopped` : `Banners from ${item.appName} back on`, { label: 'Undo', run: () => void calm.invoke('muteBanners', item.pkg, item.appName, !on) })
  }
  const fail = usePhoneFail()
  // A reply sent while the phone was away waits here until it is back.
  const held = useHeld((h) => h.t === 'notif.reply' && h.params.key === item.key)

  const send = async (reply: string) => {
    if (!reply.trim()) return
    setSending(true)
    try {
      const waits = await replySend({ t: 'notif.reply', params: { key: item.key, text: reply.trim() } })
      setText('')
      setReplying(false)
      if (!waits) toast('Sent')
    } catch (error) {
      fail(error, 'notif.reply')
    } finally {
      setSending(false)
    }
  }

  const notif = rich(item)
  const pictureFrom = pictures ? phoneId : undefined
  const lead = pictures ? leadPicture(notif) : undefined
  const counterpart = counterpartOf(item, features)?.name ?? null
  const link = linkIn(notif)
  const replies = quickReplies(notif)
  const act = (action: RichAction) => {
    void request('notif.action', { key: item.key, actionId: action.id }).catch(fail)
  }
  const openIt = (where: OpenWhere) => {
    if (!phoneId) return
    void calm.invoke('notifOpen', phoneId, item.key, where).then(
      (opened) => {
        if (!opened) toast(where === 'phone' ? 'The phone did not open it' : 'Nothing here opens it')
        else if (where === 'phone') toast(`Opened on ${phoneName}`)
      },
      fail,
    )
  }

  useEffect(() => {
    if (away) return
    const where = enterAction({ app: !!counterpart, phone: !!notif.canOpen, link: !!link, reply: item.canReply })
    if (!where) return
    const map = enters.current
    const run = () => (where === 'reply' ? setReplying(true) : openIt(where))
    map.set(item.key, run)
    return () => {
      if (map.get(item.key) === run) map.delete(item.key)
    }
  })

  const appIcon = <PhoneImage kind="icon" id={item.pkg} className="h-full w-full" />
  const title = (notif.conversation?.group && notif.conversation.title) || item.title
  const hasButtons = !away && (item.canReply || notif.actions.length > 0 || !!notif.canOpen || !!counterpart || !!link)
  return (
    <ContextMenu>
      <ContextMenuTrigger asChild>
        <div
          ref={box}
          className={`group rounded-[20px] bg-ink/[0.07] px-[18px] py-3.5 transition-shadow liquid:rounded-[22px] liquid:glass ${away ? 'opacity-55' : ''} ${stacked ? '-mt-1 ml-5' : ''} ${focused || picked ? 'ring-2 ring-ink/40' : ''}`}
        >
          <div className="flex items-start gap-3">
            <div className="mt-0.5">
              <NotifAvatar
                phoneId={pictureFrom}
                notif={notif}
                size={28}
                appIcon={appIcon}
                fallback={<PhoneImage kind="icon" id={item.pkg} className="h-7 w-7 shrink-0 rounded-lg" />}
              />
            </div>
            <div className="min-w-0 flex-1">
              <div className="flex items-baseline gap-2 text-[12.5px] text-muted">
                <span className="truncate">{notif.subText ? `${item.appName} · ${notif.subText}` : item.appName}</span>
                <span className="shrink-0">{clock(item.time)}</span>
                {onDismissApp && !away ? (
                  <button className="ml-auto shrink-0 text-muted opacity-0 transition-opacity hover:text-ink group-hover:opacity-100" onClick={onDismissApp}>
                    Clear {item.appName}
                  </button>
                ) : null}
              </div>
              <div className="selectable truncate text-[15px]">{title}</div>
              {notif.messages?.length ? (
                <div className="selectable mt-0.5 text-[13.5px] text-ink/70">
                  <Conversation phoneId={pictureFrom} notif={notif} count={3} pictures={pictures} />
                </div>
              ) : item.text ? (
                <div className="selectable mt-0.5 line-clamp-3 text-[13.5px] text-ink/70">{item.text}</div>
              ) : null}
              <NotifProgress notif={notif} />
              {lead ? <NotifPicture phoneId={pictureFrom} notifKey={item.key} imageId={lead} className="mt-2.5 max-h-64 w-full rounded-[14px]" /> : null}
            </div>
            {away ? null : <RoundButton icon={Cancel01Icon} label="Dismiss" size={30} onClick={onDismiss} />}
          </div>
          {hasButtons && !replying ? (
            <div className="mt-3 pl-10">
              <NotifButtons
                notif={notif}
                counterpart={counterpart}
                link={link}
                replies={replies}
                disabled={sending}
                onReply={() => setReplying(true)}
                onQuickReply={(reply) => void send(reply)}
                onAction={act}
                onOpen={openIt}
              />
            </div>
          ) : null}
          {replying ? (
            <div className="mt-3 pl-10">
              <PillField
                value={text}
                onChange={setText}
                onSubmit={() => void send(text)}
                autoFocus
                disabled={sending}
                placeholder={`Reply to ${title}`}
                trailing={<RoundButton icon={ArrowUp02Icon} label={away ? `Send when ${phoneName} is back` : 'Send'} size={38} active={!!text.trim()} disabled={sending} onClick={() => void send(text)} />}
              />
            </div>
          ) : null}
          {held.map((h) => (
            <div key={h.id} className="mt-3 pl-10">
              <HeldReply held={h} />
            </div>
          ))}
        </div>
      </ContextMenuTrigger>
      <ContextMenuContent>
        {muted ? (
          <ContextMenuItem onSelect={() => mute(false)}>Show banners from {item.appName} again</ContextMenuItem>
        ) : (
          <ContextMenuItem onSelect={() => mute(true)}>Stop banners from {item.appName} on this computer</ContextMenuItem>
        )}
      </ContextMenuContent>
    </ContextMenu>
  )
}
