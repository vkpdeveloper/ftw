import { ArrowUp02Icon, Cancel01Icon } from '@hugeicons/core-free-icons'
import { AnimatePresence } from 'motion/react'
import { useEffect, useRef, useState, useSyncExternalStore, type ReactNode } from 'react'
import type { Notif } from '../../shared/protocol'
import { counterpartOf, groupByApp, linkIn, quickReplies, rich, type OpenWhere, type RichAction } from '../../shared/richnotif'
import { calm, clock, request, RequestError, useNow, useSnapshotPart } from '../lib/calm'
import { ACTION_TOAST_MS, AwayNote, Empty, Page, PhoneImage, Pill, PillField, RoundButton, Rise, Segmented, useToast } from '../ui/kit'
import { Conversation, leadPicture, NotifAvatar, NotifButtons, NotifPicture, NotifProgress } from '../ui/RichNotif'
import { NotifHistory } from './NotifHistory'

type Tab = 'now' | 'history'
/** Which list shows, kept while the page is left and opened again. */
let lastTab: Tab = 'now'

/** The notification the page should show: picked in the tray's Recent notifications. */
let focusKey: string | null = null
let focusTimer: ReturnType<typeof setTimeout> | undefined
const focusListeners = new Set<() => void>()
/** Marks [key] for a moment, on the Now list. */
export function focusNotif(key: string | null) {
  clearTimeout(focusTimer)
  focusKey = key
  if (key) {
    lastTab = 'now'
    focusTimer = setTimeout(() => focusNotif(null), 3000)
  }
  for (const listener of focusListeners) listener()
}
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
 * Dismissals wait out the Undo toast before reaching the phone. Kept outside
 * the view so leaving the page does not lose or cancel them.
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
      for (const key of keys) {
        pending.set(
          key,
          setTimeout(() => {
            pending.delete(key)
            void calm.invoke('event', 'notif.dismiss', { key })
          }, ACTION_TOAST_MS),
        )
      }
      setHidden(new Set(pending.keys()))
      toast(text, { label: 'Undo', run: () => show(keys) })
    },
  }
}

export function Notifications() {
  const [tab, setTab] = useState<Tab>(lastTab)
  const focused = useFocusKey()
  useEffect(() => {
    if (focused) setTab('now')
  }, [focused])
  lastTab = tab
  const tabs = (
    <div className="w-[190px]">
      <Segmented
        options={[
          { value: 'now', label: 'Now' },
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
  const clearAll = () => dismiss(items.map((item) => item.key), items.length === 1 ? `Dismissed ${items[0].appName}` : `Cleared ${items.length} notifications`)
  return (
    <Page
      title="Notifications"
      trailing={
        <div className="flex items-center gap-2">
          {connected && items.length ? <Pill onClick={clearAll}>Clear all</Pill> : null}
          {tabs}
        </div>
      }
    >
      <AwayNote />
      {!items.length ? (
        <Empty title="Nothing waiting" />
      ) : (
        <div className="flex flex-col gap-2.5 pt-2">
          <AnimatePresence initial={false}>
            {groupByApp(items).flatMap((group) =>
              group.items.map((item, index) => (
                <Rise key={item.key} index={index}>
                  {/* An app with several notifications reads as one stack: the first carries the name, the rest tuck under it. */}
                  <Item
                    item={item}
                    focused={item.key === focusKey}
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
  stacked,
  away,
  onDismiss,
  onDismissApp,
}: {
  item: Notif
  /** Picked in the tray: scrolled into view and marked for a moment. */
  focused?: boolean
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
    box.current?.scrollIntoView({ block: 'center', behavior: 'smooth' })
  }, [focused])
  const fail = (error: unknown) => toast(error instanceof RequestError ? `The phone said: ${error.message}` : 'The phone did not respond')

  const send = async (reply: string) => {
    if (!reply.trim()) return
    setSending(true)
    try {
      await request('notif.reply', { key: item.key, text: reply.trim() })
      setText('')
      setReplying(false)
      toast('Sent')
    } catch (error) {
      fail(error)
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

  const appIcon = <PhoneImage kind="icon" id={item.pkg} className="h-full w-full" />
  const title = (notif.conversation?.group && notif.conversation.title) || item.title
  const hasButtons = !away && (item.canReply || notif.actions.length > 0 || !!notif.canOpen || !!counterpart || !!link)
  return (
    <div
      ref={box}
      className={`group rounded-[20px] bg-ink/[0.07] px-[18px] py-3.5 transition-shadow liquid:rounded-[22px] liquid:glass ${away ? 'opacity-55' : ''} ${stacked ? '-mt-1 ml-5' : ''} ${focused ? 'ring-2 ring-ink/40' : ''}`}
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
          <div className="flex items-baseline gap-2 text-[12.5px] text-ink/45">
            <span className="truncate">{notif.subText ? `${item.appName} · ${notif.subText}` : item.appName}</span>
            <span className="shrink-0">{clock(item.time)}</span>
            {onDismissApp && !away ? (
              <button className="ml-auto shrink-0 text-ink/45 opacity-0 transition-opacity hover:text-ink group-hover:opacity-100" onClick={onDismissApp}>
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
            trailing={<RoundButton icon={ArrowUp02Icon} label="Send" size={38} active={!!text.trim()} disabled={sending} onClick={() => void send(text)} />}
          />
        </div>
      ) : null}
    </div>
  )
}
