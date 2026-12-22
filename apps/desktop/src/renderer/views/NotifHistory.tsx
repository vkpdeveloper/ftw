import { Cancel01Icon, Search01Icon } from '@hugeicons/core-free-icons'
import { useEffect, useLayoutEffect, useRef, useState, type ReactNode } from 'react'
import { historyKeptNote, type HistoryItem, type HistoryMark, type HistoryPage, type HistoryStats } from '../../shared/history'
import { calm, usePush, useSnapshotPart } from '../lib/calm'
import { useNavigate } from '../lib/nav'
import { openSettingsAt } from '../lib/settingsjump'
import { dayLabel } from '../lib/format'
import { Empty, GroupLabel, Icon, PhoneImage, Pill, PillField, Rise, useToast } from '../ui/kit'

const PAGE = 60
/** Typing waits this long before it searches, so a word typed fast is one search. */
const DEBOUNCE_MS = 70

/** The search and filter, kept while the page is left and opened again. */
let kept = { text: '', pkg: '', phoneId: '' }
/** Starts the next History page on a search: a notification picked in the bar that the phone no longer shows. */
export function searchHistory(text: string) {
  kept = { text, pkg: '', phoneId: '' }
}

/** Set once History has said how long it keeps things, so it says so only on the first visit. */
const TOLD_KEY = 'calmos.historyKeptTold'

function toldBefore(): boolean {
  try {
    return localStorage.getItem(TOLD_KEY) === '1'
  } catch {
    return true
  }
}

/** "Kept on this computer for 90 days. Change in Settings.", on the first visit only; it stays until the page is left. */
function KeptNote() {
  const days = useSnapshotPart((s) => s.settings.notifHistoryDays ?? 0)
  const navigate = useNavigate()
  const [show] = useState(() => !toldBefore())
  useEffect(() => {
    if (!show) return
    try {
      localStorage.setItem(TOLD_KEY, '1')
    } catch {}
  }, [show])
  if (!show) return null
  const [kept, rest] = historyKeptNote(days).split('. ')
  return (
    <div className="px-1.5 pt-2.5 text-[12.5px] text-ink/60">
      {kept}.{' '}
      <button className="underline decoration-ink/30 underline-offset-2 hover:text-ink" onClick={() => openSettingsAt(navigate, 'history')}>
        {rest}
      </button>
    </div>
  )
}

/**
 * Every notification that reached this computer, kept here only, with a
 * search that forgives typos and half-typed words (main/historyindex.ts).
 */
export function NotifHistory() {
  const on = useSnapshotPart((s) => s.settings.notifHistory !== false)
  const toast = useToast()
  const [text, setText] = useState(kept.text)
  const [pkg, setPkg] = useState(kept.pkg)
  const [phoneId, setPhoneId] = useState(kept.phoneId)
  const [page, setPage] = useState<HistoryPage | null>(null)
  const [stats, setStats] = useState<HistoryStats | null>(null)
  const [more, setMore] = useState(false)
  const [forgetting, setForgetting] = useState(false)
  const asked = useRef(0)
  kept = { text, pkg, phoneId }

  const run = async (count: number) => {
    const ask = ++asked.current
    const next = await calm.invoke('historySearch', { text, pkg: pkg || undefined, phoneId: phoneId || undefined, offset: 0, limit: count })
    if (ask === asked.current) setPage(next)
  }
  const refreshStats = () => void calm.invoke('historyStats').then(setStats)

  useEffect(() => {
    const timer = setTimeout(() => void run(PAGE), text ? DEBOUNCE_MS : 0)
    return () => clearTimeout(timer)
  }, [text, pkg, phoneId])
  useEffect(refreshStats, [])
  // Something came in, or was deleted: the same view again, as far as it was scrolled.
  const shown = useRef(PAGE)
  shown.current = Math.max(PAGE, page?.items.length ?? 0)
  usePush((event) => {
    if (event.type !== 'history') return
    void run(Math.min(200, shown.current))
    refreshStats()
  })
  // While the history is still being read after a start, look again shortly.
  useEffect(() => {
    if (!stats?.loading) return
    const timer = setTimeout(() => {
      refreshStats()
      void run(PAGE)
    }, 400)
    return () => clearTimeout(timer)
  }, [stats])

  const loadMore = async () => {
    if (!page || more || page.items.length >= page.total) return
    setMore(true)
    const ask = asked.current
    const next = await calm.invoke('historySearch', { text, pkg: pkg || undefined, phoneId: phoneId || undefined, offset: page.items.length, limit: PAGE })
    setMore(false)
    if (ask !== asked.current) return
    setPage((had) => (had ? { ...next, items: [...had.items, ...next.items.filter((i) => !had.items.some((h) => h.id === i.id))] } : next))
  }

  // Load the next page as the end comes into view.
  const end = useRef<HTMLDivElement>(null)
  useEffect(() => {
    const el = end.current
    if (!el) return
    const watch = new IntersectionObserver((seen) => seen.some((s) => s.isIntersecting) && void loadMore(), { rootMargin: '600px' })
    watch.observe(el)
    return () => watch.disconnect()
  })

  const forget = async () => {
    const app = stats?.apps.find((a) => a.pkg === pkg)
    setForgetting(false)
    await calm.invoke('historyForget', pkg)
    setPkg('')
    toast(`Deleted ${app?.appName ?? 'that app'}'s history`)
  }

  const empty = stats && !stats.loading && stats.count === 0
  if (!on && empty) {
    return (
      <Empty
        title="Notification history is off"
        body="Turn it on to keep every notification from your phone on this computer, to search later."
        action={<Pill onClick={() => void calm.invoke('setSettings', { notifHistory: true })}>Turn on</Pill>}
      />
    )
  }
  if (empty)
    return (
      <>
        <KeptNote />
        <Empty title="Nothing saved yet" body="Notifications from your phone are kept here as they come in, on this computer only." />
      </>
    )

  const items = page?.items ?? []
  const appName = stats?.apps.find((a) => a.pkg === pkg)?.appName
  return (
    <div className="pt-1">
      <PillField
        icon={Search01Icon}
        value={text}
        onChange={setText}
        autoFocus
        find
        placeholder={stats?.count ? `Search ${stats.count.toLocaleString()} notifications` : 'Search notifications'}
        trailing={text ? <ClearButton onClick={() => setText('')} /> : null}
      />
      <KeptNote />
      <Filters stats={stats} pkg={pkg} onPkg={setPkg} phoneId={phoneId} onPhone={setPhoneId} />
      <div className="flex min-h-8 items-center justify-between gap-3 px-1.5 pt-1 text-[12.5px] text-muted">
        <span>{page ? countLine(page.total, !!text, appName) : stats?.loading ? 'Reading history' : ''}</span>
        {!on ? <span>Saving is off</span> : null}
        {pkg && !forgetting ? (
          <button className="hover:text-ink" onClick={() => setForgetting(true)}>
            Delete {appName ?? 'this app'}'s history
          </button>
        ) : null}
        {pkg && forgetting ? (
          <span className="flex items-center gap-2">
            <Pill onClick={() => setForgetting(false)}>Keep</Pill>
            <Pill active onClick={() => void forget()}>
              Delete
            </Pill>
          </span>
        ) : null}
      </div>
      {page && !items.length ? <Empty title={text ? `Nothing matches "${text.trim()}"` : 'Nothing here'} body={text ? 'Try fewer words, or another spelling.' : undefined} /> : null}
      <Days items={items} search={text} />
      <div ref={end} className="h-px" />
      {page && items.length < page.total ? (
        <div className="flex justify-center pt-4">
          <Pill disabled={more} onClick={() => void loadMore()}>
            Load more
          </Pill>
        </div>
      ) : null}
    </div>
  )
}

function countLine(total: number, searching: boolean, appName?: string): string {
  const count = total === 1 ? '1 notification' : `${total.toLocaleString()} notifications`
  if (searching) return total === 1 ? '1 match' : `${total.toLocaleString()} matches`
  return appName ? `${count} from ${appName}` : count
}

function ClearButton({ onClick }: { onClick: () => void }) {
  return (
    <button onClick={onClick} aria-label="Clear search" className="mr-2 grid h-7 w-7 place-items-center rounded-full text-muted hover:bg-surface-strong hover:text-ink">
      <Icon icon={Cancel01Icon} size={14} />
    </button>
  )
}

/** All apps, then each app in the history, most notifications first; phones too when there are two or more. */
function Filters({
  stats,
  pkg,
  onPkg,
  phoneId,
  onPhone,
}: {
  stats: HistoryStats | null
  pkg: string
  onPkg: (pkg: string) => void
  phoneId: string
  onPhone: (id: string) => void
}) {
  if (!stats || stats.apps.length < 2) return null
  return (
    <div className="flex flex-col gap-2 pt-3">
      <div className="-mx-1 flex [scrollbar-width:none] gap-1.5 overflow-x-auto px-1 pb-0.5">
        <Chip active={!pkg} onClick={() => onPkg('')}>
          All apps
        </Chip>
        {stats.apps.map((app) => (
          <Chip key={app.pkg} active={pkg === app.pkg} onClick={() => onPkg(pkg === app.pkg ? '' : app.pkg)}>
            <PhoneImage kind="icon" id={app.pkg} className="h-[18px] w-[18px] shrink-0 rounded-[5px]" />
            {app.appName}
          </Chip>
        ))}
      </div>
      {stats.phones.length > 1 ? (
        <div className="flex gap-1.5">
          <Chip active={!phoneId} onClick={() => onPhone('')}>
            All phones
          </Chip>
          {stats.phones.map((phone) => (
            <Chip key={phone.id} active={phoneId === phone.id} onClick={() => onPhone(phoneId === phone.id ? '' : phone.id)}>
              {phone.name}
            </Chip>
          ))}
        </div>
      ) : null}
    </div>
  )
}

function Chip({ active, onClick, children }: { active: boolean; onClick: () => void; children: ReactNode }) {
  return (
    <button
      onClick={onClick}
      className={`inline-flex h-8 shrink-0 items-center gap-1.5 rounded-full px-3 text-[13px] transition-colors ${
        active ? 'bg-ink text-bg' : 'bg-surface text-ink/70 hover:bg-surface-strong hover:text-ink liquid:glass liquid:hover:bg-surface-strong'
      }`}
    >
      {children}
    </button>
  )
}

/**
 * The results by day, each day one card, newest first: the matches first,
 * then the close matches, found with a typo forgiven, by day again.
 */
function Days({ items, search }: { items: HistoryItem[]; search: string }) {
  const days: { label: string; close: boolean; items: HistoryItem[] }[] = []
  for (const item of items) {
    const label = dayLabel(item.time)
    const close = !!item.close
    const last = days[days.length - 1]
    if (last?.label === label && last.close === close) last.items.push(item)
    else days.push({ label, close, items: [item] })
  }
  const firstClose = days.findIndex((day) => day.close)
  return (
    <>
      {days.map((day, i) => (
        <section key={`${day.close ? 'close' : 'match'}-${day.label}-${i}`}>
          {i === firstClose ? (
            <div className="px-1.5 pt-7 text-[12.5px] text-muted">{firstClose === 0 ? 'No exact matches. Close matches:' : 'Close matches'}</div>
          ) : null}
          <GroupLabel>{day.label}</GroupLabel>
          <div className="overflow-hidden rounded-[20px] bg-ink/[0.07] liquid:bg-surface liquid:glass-rim [&>*+*]:border-t [&>*+*]:border-ink/[0.07]">
            {day.items.map((item, index) => (
              <Rise key={item.id} index={Math.min(index, 8)}>
                <Entry item={item} search={search} />
              </Rise>
            ))}
          </div>
        </section>
      ))}
    </>
  )
}

function Entry({ item, search }: { item: HistoryItem; search: string }) {
  const [open, setOpen] = useState(false)
  /** The whole entry, asked for when only a part of its text came with the list. */
  const [whole, setWhole] = useState<HistoryItem | null>(null)
  const body = useRef<HTMLDivElement>(null)
  const line = useRef<HTMLDivElement>(null)
  const [clipped, setClipped] = useState(false)
  useLayoutEffect(() => {
    if (open) return
    const measure = () => {
      const el = body.current
      const head = line.current
      setClipped((!!el && el.scrollHeight > el.clientHeight + 1) || (!!head && head.scrollWidth > head.clientWidth))
    }
    measure()
    const watch = new ResizeObserver(measure)
    if (body.current) watch.observe(body.current)
    if (line.current) watch.observe(line.current)
    return () => watch.disconnect()
  }, [open, item])
  useEffect(() => {
    if (!open || !item.cut) return
    let left = false
    void calm.invoke('historyEntry', item.id, search).then((entry) => !left && setWhole(entry))
    return () => {
      left = true
    }
  }, [open, item, search])

  const shown = open && whole?.id === item.id ? whole : item
  const time = new Date(item.time).toLocaleTimeString([], { hour: 'numeric', minute: '2-digit' })
  // A message in a conversation reads "Sender" with the conversation's name beside the app.
  const head = item.sender ? item.sender : item.title
  const place = item.sender && item.title && item.title !== item.sender ? item.title : null
  const gone = item.gone === 'deleted' ? 'Deleted later' : item.gone === 'removed' ? 'Removed later' : null
  return (
    <div className="flex items-start gap-3 px-[18px] py-3">
      <PhoneImage kind="icon" id={item.pkg} className="mt-0.5 h-7 w-7 shrink-0 rounded-lg" />
      <div className="min-w-0 flex-1">
        <div className="flex items-baseline gap-2 text-[12.5px] text-muted">
          <span className="truncate">
            <Marked text={item.appName} marks={item.marks?.appName} />
            {place ? (
              <>
                {' · '}
                <Marked text={place} marks={item.marks?.title} />
              </>
            ) : null}
            {item.subText ? (
              <>
                {' · '}
                <Marked text={item.subText} marks={item.marks?.subText} />
              </>
            ) : null}
          </span>
          {gone ? <span className="shrink-0 rounded-full bg-ink/[0.1] px-2 py-px text-[11.5px] text-ink/80">{gone}</span> : null}
          <span className="ml-auto shrink-0 tabular-nums">{time}</span>
        </div>
        {head ? (
          <div ref={line} className={`selectable text-[15px] ${open ? 'break-words' : 'truncate'}`}>
            <Marked text={head} marks={item.sender ? item.marks?.sender : item.marks?.title} />
          </div>
        ) : null}
        {item.text ? (
          <div ref={body} className={`selectable mt-0.5 whitespace-pre-line break-words text-[13.5px] text-ink/70 ${open ? '' : 'line-clamp-3'}`}>
            <Marked text={shown.text} marks={shown.marks?.text} />
          </div>
        ) : null}
        {open || clipped || item.cut ? (
          <button className="mt-1 text-[12.5px] text-muted hover:text-ink" aria-expanded={open} onClick={() => setOpen(!open)}>
            {open ? 'Show less' : 'Show all'}
          </button>
        ) : null}
        {item.codeHidden ? <div className="mt-1 text-[12px] text-muted">Sign-in code hidden</div> : null}
      </div>
    </div>
  )
}

/** [text] with its matched stretches drawn as marks. */
function Marked({ text, marks }: { text: string; marks?: HistoryMark[] }) {
  if (!marks?.length) return <>{text}</>
  const parts: ReactNode[] = []
  let at = 0
  for (const [start, end] of marks) {
    if (start < at) continue
    if (start > at) parts.push(text.slice(at, start))
    parts.push(
      <mark key={start} className="rounded-[4px] bg-ink/[0.16] px-[1px] text-ink">
        {text.slice(start, end)}
      </mark>,
    )
    at = end
  }
  if (at < text.length) parts.push(text.slice(at))
  return <>{parts}</>
}
