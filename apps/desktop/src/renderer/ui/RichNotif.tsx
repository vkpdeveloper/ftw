import {
  BubbleChatIcon,
  Call02Icon,
  Delete02Icon,
  InboxIcon,
  LinkSquare02Icon,
  Notification03Icon,
  NotificationOff03Icon,
  SmartPhone01Icon,
  Tick02Icon,
} from '@hugeicons/core-free-icons'
import { useEffect, useState, type ReactNode } from 'react'
import { siteOf, type OpenWhere, type RichAction, type RichMessage, type RichNotif, type Semantic } from '../../shared/richnotif'
import { calm } from '../lib/calm'
import { Icon, Pill } from './kit'

/*
 * The pieces phone notifications share between the banners and the
 * Notifications page: sender photos, pictures, the conversation, and the row
 * of buttons. Everything here falls back to the plain notification when an
 * older phone sends none of it.
 */

const KEEP = 80
/** Pictures this window already has, as data URLs. Misses are asked again next time. */
const kept = new Map<string, string>()
const asking = new Map<string, Promise<string | null>>()

/** A notification's picture or sender photo, or null while it loads, when there is none, or when [phoneId] is undefined. */
export function useNotifImage(phoneId: string | undefined, key: string, imageId: string | undefined): string | null {
  const id = phoneId && imageId ? `${phoneId}\n${key}\n${imageId}` : null
  const [url, setUrl] = useState<string | null>(() => (id ? kept.get(id) ?? null : null))
  useEffect(() => {
    if (!id || !phoneId || !imageId) {
      setUrl(null)
      return
    }
    const have = kept.get(id)
    if (have) {
      setUrl(have)
      return
    }
    setUrl(null)
    let live = true
    let job = asking.get(id)
    if (!job) {
      job = calm.invoke('notifImage', phoneId, key, imageId).catch(() => null)
      asking.set(id, job)
      void job.then((found) => {
        asking.delete(id)
        if (!found) return
        kept.set(id, found)
        while (kept.size > KEEP) kept.delete(kept.keys().next().value!)
      })
    }
    void job.then((found) => live && setUrl(found))
    return () => {
      live = false
    }
  }, [id, phoneId, key, imageId])
  return url
}

/**
 * The sender's photo with the app's icon tucked in its corner, or [fallback]
 * (the app icon as it always showed) when there is no photo.
 */
export function NotifAvatar({
  phoneId,
  notif,
  size,
  appIcon,
  fallback,
}: {
  phoneId: string | undefined
  notif: RichNotif
  size: number
  appIcon: ReactNode
  fallback: ReactNode
}) {
  const photo = useNotifImage(phoneId, notif.key, notif.avatar)
  if (!photo) return <>{fallback}</>
  const badge = Math.round(size * 0.46)
  return (
    <div className="relative shrink-0" style={{ width: size, height: size }}>
      <img src={photo} alt="" draggable={false} className="h-full w-full rounded-full object-cover" />
      <div className="absolute -bottom-1 -right-1 overflow-hidden rounded-[6px] ring-2 ring-bg liquid:ring-[rgb(30_30_33)]" style={{ width: badge, height: badge }}>
        {appIcon}
      </div>
    </div>
  )
}

/** A notification's big picture, or a message's, fading in once it arrives. */
export function NotifPicture({ phoneId, notifKey, imageId, className = '' }: { phoneId: string | undefined; notifKey: string; imageId: string | undefined; className?: string }) {
  const url = useNotifImage(phoneId, notifKey, imageId)
  if (!url) return null
  return <img src={url} alt="" draggable={false} className={`object-cover ${className}`} />
}

/** The picture a notification leads with: its own, else the newest message's. */
export const leadPicture = (notif: RichNotif) => notif.picture ?? notif.messages?.at(-1)?.picture

/**
 * The newest [count] messages of a conversation. Names show in group chats
 * and on the owner's own lines; a one-to-one chat already has the name as
 * its title. Older phones send no conversation, so every line keeps its name.
 */
export function Conversation({
  phoneId,
  notif,
  count,
  pictures,
  clamp = 2,
}: {
  phoneId: string | undefined
  notif: RichNotif
  count: number
  pictures: boolean
  clamp?: number
}) {
  const rows = (notif.messages ?? []).slice(-count)
  // Some apps leave a group unflagged, so more than one sender counts as a group too.
  const group = notif.conversation?.group || new Set(rows.filter((m) => !m.me).map((m) => m.sender)).size > 1
  const named = (m: RichMessage) => (notif.conversation ? group || m.me : true)
  return (
    <div className="space-y-1">
      {rows.map((m, i) => (
        <div key={`${m.time}-${i}`} className="flex items-start gap-2">
          {group && !m.me ? (
            <div className="mt-[3px] h-4 w-4 shrink-0 overflow-hidden rounded-full bg-surface">
              {pictures ? <NotifPicture phoneId={phoneId} notifKey={notif.key} imageId={m.avatar} className="h-full w-full" /> : null}
            </div>
          ) : null}
          <div className={`min-w-0 flex-1 ${clamp === 3 ? 'line-clamp-3' : clamp === 1 ? 'line-clamp-1' : 'line-clamp-2'}`}>
            {named(m) ? <span className="text-ink/45">{m.me || !m.sender ? 'You' : m.sender}: </span> : null}
            {m.text}
          </div>
          {pictures && m.picture && i === rows.length - 1 && m.picture !== leadPicture(notif) ? (
            <NotifPicture phoneId={phoneId} notifKey={notif.key} imageId={m.picture} className="h-9 w-9 shrink-0 rounded-md" />
          ) : null}
        </div>
      ))}
    </div>
  )
}

/** A thin bar for a notification that reports progress with an end. */
export function NotifProgress({ notif }: { notif: RichNotif }) {
  const p = notif.progress
  if (!p || p.indeterminate || p.max <= 0) return null
  return (
    <div className="mt-2 h-1 overflow-hidden rounded-full bg-ink/10">
      <div className="h-full rounded-full bg-ink/60" style={{ width: `${Math.round((p.value / p.max) * 100)}%` }} />
    </div>
  )
}

const SEMANTIC_ICONS: Partial<Record<Semantic, Parameters<typeof Icon>[0]['icon']>> = {
  reply: BubbleChatIcon,
  mark_read: Tick02Icon,
  delete: Delete02Icon,
  archive: InboxIcon,
  mute: NotificationOff03Icon,
  unmute: Notification03Icon,
  call: Call02Icon,
}

/**
 * The buttons under a notification: Reply, the phone's ready-made answers,
 * the app's own buttons with an icon for what each does, then ways to open
 * it on the phone, in its app here, or the link written in it.
 */
export function NotifButtons({
  notif,
  counterpart,
  link,
  replies,
  disabled,
  onReply,
  onQuickReply,
  onAction,
  onOpen,
}: {
  notif: RichNotif
  counterpart: string | null
  link: string | null
  replies: string[]
  disabled?: boolean
  onReply?: () => void
  onQuickReply: (text: string) => void
  onAction: (action: RichAction) => void
  onOpen: (where: OpenWhere) => void
}) {
  return (
    <div className="flex flex-wrap gap-2">
      {notif.canReply && onReply ? (
        <Pill disabled={disabled} onClick={onReply}>
          <Icon icon={BubbleChatIcon} size={15} />
          Reply
        </Pill>
      ) : null}
      {replies.map((text) => (
        <Pill key={`q-${text}`} disabled={disabled} title={`Send "${text}"`} onClick={() => onQuickReply(text)}>
          {text}
        </Pill>
      ))}
      {notif.actions.map((action) => {
        const icon = action.semantic ? SEMANTIC_ICONS[action.semantic] : undefined
        return (
          <Pill key={action.id} disabled={disabled} onClick={() => onAction(action)}>
            {icon ? <Icon icon={icon} size={15} /> : null}
            {action.title}
          </Pill>
        )
      })}
      {notif.canOpen ? (
        <Pill disabled={disabled} title="Opens it on your phone, as a tap there would" onClick={() => onOpen('phone')}>
          <Icon icon={SmartPhone01Icon} size={15} />
          Open on phone
        </Pill>
      ) : null}
      {counterpart ? (
        <Pill onClick={() => onOpen('app')}>
          <Icon icon={LinkSquare02Icon} size={15} />
          Open in {counterpart}
        </Pill>
      ) : null}
      {link ? (
        <Pill title={link} onClick={() => onOpen('link')}>
          <Icon icon={LinkSquare02Icon} size={15} />
          {siteOf(link)}
        </Pill>
      ) : null}
    </div>
  )
}
