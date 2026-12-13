import { ArrowUp02Icon, Cancel01Icon, SmartPhone01Icon } from '@hugeicons/core-free-icons'
import { AnimatePresence, motion } from 'motion/react'
import { useCallback, useEffect, useRef, useState } from 'react'
import { bannersDue, spokenBanner } from '../../shared/banners'
import type { Banner, BannerDo } from '../../shared/bridge'
import { quickReplies, type OpenWhere, type RichAction } from '../../shared/richnotif'
import { calm, clock, usePush } from '../lib/calm'
import { Icon, Pill, PillField, RoundButton, spring } from '../ui/kit'
import { Conversation, leadPicture, NotifAvatar, NotifButtons, NotifPicture, NotifProgress } from '../ui/RichNotif'
import calmIcon from '../../../resources/icon.png'

/*
 * Liquid glass for this window is drawn in the page: a transparent window's
 * backdrop-filter sees only the page, never the desktop, so the cards carry a
 * near-solid glass fill with the rim and a shadow kept inside the window's room.
 */
const STACK_PILL =
  'rounded-full bg-bg px-3.5 py-1.5 text-[13px] text-ink/80 shadow-[0_0_0_1px_var(--surface-strong)] hover:text-ink ' +
  'liquid:bg-[rgb(30_30_33/0.86)] liquid:shadow-[inset_0_0.5px_0_var(--glass-rim),inset_0_0_0_0.5px_var(--glass-edge),0_4px_12px_-4px_rgb(0_0_0/0.45)]'
/** The cards behind the newest one, drawn as edges peeking out under it. */
const PEEK =
  'absolute -z-10 rounded-[20px] bg-bg shadow-[0_6px_16px_rgba(0,0,0,0.3),0_0_0_1px_var(--surface-strong)] ' +
  'liquid:bg-[rgb(30_30_33/0.84)] liquid:shadow-[inset_0_0_0_0.5px_var(--glass-edge),0_6px_16px_-6px_rgb(0_0_0/0.5)]'
const PEEK_STEP = 8
const PEEK_HEIGHT = 48
/** Long enough for a card's exit and the stack closing up, so the shrinking window never clips them. */
const SHRINK_DELAY_MS = 420
/**
 * Clear room the window keeps beyond the cards. A card arriving, or a card
 * opening its actions or reply field, grows the stack by less than this, so
 * the window is already big enough before it catches up and no card is cut.
 * Clicks go through this room to the apps below (except on Linux).
 */
const ROOM = 100
/** The tallest card (two lines of text) with the gap under it, used to cap how many fit on the screen. */
const CARD_MAX = 126
/** Padding around the stack and the Clear all row. */
const CHROME = 80
/** Before any banner says where it sits: Windows starts in the bottom corner, the rest at the top. */
const BOTTOM_DEFAULT = navigator.userAgent.includes('Windows')

/** A banner as this window holds it: [at] is when its few seconds started. */
type Shown = Banner & { at: number }

/**
 * The banner window: the newest card on top with the rest stacked behind it.
 * Pointing at the stack fans it out, never more than fit on the screen (the
 * rest stay as the N more count), with Clear all, which closes the stack here
 * only; the phone keeps them.
 * Each banner leaves after its time (Settings > Keep on screen, or a few
 * seconds for CalmOS's own notices), or stays until closed; hovering the
 * stack or typing a reply holds them all, and letting go gives each its full
 * time again. In the bottom corner the stack grows upwards.
 * Only the cards take the mouse: everywhere else clicks go to the apps below.
 */
export function Banners() {
  const [list, setList] = useState<Shown[]>([])
  const [hover, setHover] = useState(false)
  const [replying, setReplying] = useState<string | null>(null)
  const [expanded, setExpanded] = useState(false)
  const stack = useRef<HTMLDivElement>(null)
  const count = useRef(0)
  count.current = list.length
  const held = hover || replying !== null
  const heldNow = useRef(held)
  heldNow.current = held

  usePush((event) => {
    if (event.type === 'banner') setList((all) => [{ ...event.banner, at: Date.now() }, ...all.filter((b) => b.id !== event.banner.id)])
    else if (event.type === 'bannerGone') setList((all) => all.filter((b) => b.id !== event.id))
    else if (event.type === 'bannerReply') {
      // Reply to the latest notification: that card comes to the top of the stack with its reply field open.
      setList((all) => {
        const banner = all.find((b) => b.id === event.id)
        return banner ? [banner, ...all.filter((b) => b.id !== event.id)] : all
      })
      setReplying(event.id)
      void calm.invoke('bannerFocus', true)
    }
  })

  // The window ignores the mouse (main forwards moves) until the pointer is over a card or a pill.
  const over = useRef(false)
  const point = useCallback((on: boolean) => {
    if (on === over.current) return
    over.current = on
    setHover(on)
    void calm.invoke('bannerMouse', on)
  }, [])
  useEffect(() => {
    const move = (e: MouseEvent) => point(e.target instanceof Element && !!e.target.closest('[data-hit]'))
    const leave = () => point(false)
    window.addEventListener('mousemove', move)
    document.documentElement.addEventListener('mouseleave', leave)
    return () => {
      window.removeEventListener('mousemove', move)
      document.documentElement.removeEventListener('mouseleave', leave)
    }
  }, [point])
  useEffect(() => {
    if (!list.length) point(false)
  }, [list.length, point])

  useEffect(() => {
    if (replying && !list.some((b) => b.id === replying)) {
      setReplying(null)
      void calm.invoke('bannerFocus', false)
    }
  }, [list, replying])

  useEffect(() => {
    if (!held) setList((all) => all.map((b) => ({ ...b, at: Date.now() })))
  }, [held])

  useEffect(() => {
    if (held || !list.length) return
    const now = Date.now()
    const first = bannersDue(list, now)
    const due = first.gone.length ? now : first.next
    if (due === null) return
    const timer = setTimeout(() => {
      const { gone } = bannersDue(list, Date.now())
      for (const id of gone) void calm.invoke('banner', id, { type: 'close' })
      setList((all) => all.filter((b) => !gone.includes(b.id)))
    }, due - now)
    return () => clearTimeout(timer)
  }, [list, held])

  // The window grows at once and shrinks only after exits finish, always with ROOM to spare.
  const reported = useRef(0)
  const report = useCallback((height: number) => {
    reported.current = height
    return calm.invoke('bannerHeight', height)
  }, [])
  useEffect(() => {
    const el = stack.current
    if (!el) return
    let shrink: ReturnType<typeof setTimeout> | undefined
    const wanted = () => (count.current ? el.offsetHeight + ROOM : 0)
    const observer = new ResizeObserver(() => {
      clearTimeout(shrink)
      if (wanted() >= reported.current) void report(wanted())
      else shrink = setTimeout(() => void report(wanted()), SHRINK_DELAY_MS)
    })
    observer.observe(el)
    return () => observer.disconnect()
  }, [report])

  const fit = Math.max(1, Math.floor((window.screen.availHeight - ROOM - CHROME) / CARD_MAX))
  const many = list.length > 1
  // Fanning out brings several cards in at once, so the window takes their room first and they never slide in cut off.
  useEffect(() => {
    if (!held || !many) {
      setExpanded(false)
      return
    }
    if (expanded) return
    let live = true
    void (async () => {
      await report(reported.current + Math.min(list.length, fit) * CARD_MAX + CHROME)
      await new Promise(requestAnimationFrame)
      if (live && heldNow.current) setExpanded(true)
    })()
    return () => {
      live = false
    }
  }, [held, many, expanded, list.length, fit, report])

  const drop = (id: string, what: BannerDo = { type: 'close' }) => {
    setList((all) => all.filter((b) => b.id !== id))
    void calm.invoke('banner', id, what)
  }

  const clearAll = () => {
    for (const b of list) void calm.invoke('banner', b.id, { type: 'close' })
    setList([])
  }
  const visible = expanded ? Math.min(list.length, fit) : Math.min(list.length, 1)
  const hidden = list.length - visible
  const peeks = expanded ? 0 : Math.min(hidden, 2)
  const ids = new Set(list.map((b) => b.id))
  // The corner the newest banner was placed in; kept while the last one leaves.
  const bottom = useRef(BOTTOM_DEFAULT)
  if (list.length) bottom.current = list[0].bottom
  return (
    <div className={bottom.current ? 'flex h-screen flex-col justify-end' : undefined}>
      {/* The newest banner, read out politely by screen readers; the cards themselves stay quiet. */}
      <div role="status" aria-live="polite" className="sr-only">
        {list[0] ? spokenBanner(list[0]) : ''}
      </div>
      <div ref={stack} className="relative flex flex-col items-stretch gap-2 px-4 pb-5 pt-3">
        {/* popLayout takes a leaving card out of the flow at once, so the rest close up while it slides away. */}
        <AnimatePresence initial={false} mode="popLayout" custom={ids}>
          {list.slice(0, visible).map((banner, index) => (
            <motion.div
              key={banner.id}
              layout
              data-hit
              className="relative isolate"
              // A new card slides in from the side; one shown by fanning out drops from behind the top card.
              initial={index === 0 ? { opacity: 0, x: 380 } : { opacity: 0, y: -24, scale: 0.96 }}
              animate={{ opacity: 1, x: 0, y: 0, scale: 1, marginBottom: index === 0 ? peeks * PEEK_STEP : 0 }}
              // A closed card slides away; one still in the list tucks back behind the top card.
              variants={{ exit: (kept: Set<string>) => (kept.has(banner.id) ? { opacity: 0, y: -24, scale: 0.96 } : { opacity: 0, x: 380 }) }}
              exit="exit"
              transition={spring}
            >
              <AnimatePresence initial={false}>
                {index === 0 && peeks > 1 ? <Peek key="peek2" depth={2} /> : null}
                {index === 0 && peeks > 0 ? <Peek key="peek1" depth={1} /> : null}
              </AnimatePresence>
              {banner.notice ? (
                <NoticeLine banner={banner} onDrop={(what) => drop(banner.id, what)} />
              ) : (
                <Card
                  banner={banner}
                  replying={replying === banner.id}
                  onReplying={(on) => {
                    setReplying(on ? banner.id : null)
                    void calm.invoke('bannerFocus', on)
                  }}
                  onDrop={(what) => drop(banner.id, what)}
                />
              )}
            </motion.div>
          ))}
          {expanded ? (
            <motion.div key="more" layout data-hit initial={{ opacity: 0 }} animate={{ opacity: 1 }} exit={{ opacity: 0 }} transition={spring} className="flex justify-end gap-2 self-end">
              <button className={STACK_PILL} onClick={clearAll}>
                Clear all
              </button>
              {hidden > 0 ? <span className={STACK_PILL}>{hidden} more</span> : null}
            </motion.div>
          ) : null}
        </AnimatePresence>
      </div>
    </div>
  )
}

/**
 * An edge of a card waiting behind the top one; deeper ones sit lower and
 * narrower. Glass cards are see-through, so each is clipped to the sliver
 * below the card in front of it.
 */
function Peek({ depth }: { depth: 1 | 2 }) {
  return (
    <motion.div
      initial={{ opacity: 0, y: 0 }}
      animate={{ opacity: depth === 1 ? 1 : 0.7, y: depth * PEEK_STEP }}
      exit={{ opacity: 0, y: 0 }}
      transition={spring}
      className={PEEK}
      style={{ left: depth * 12, right: depth * 12, bottom: 0, height: PEEK_HEIGHT, clipPath: `inset(${PEEK_HEIGHT - PEEK_STEP}px -24px -24px -24px)` }}
    />
  )
}

/** A card's surface (its corners are its own): the page colour, or near-solid glass, with a shadow kept inside the window's room. */
const CARD =
  'relative bg-bg shadow-[0_10px_30px_rgba(0,0,0,0.35),0_0_0_1px_var(--surface-strong)] liquid:bg-[rgb(30_30_33/0.84)] liquid:shadow-[inset_0_0.5px_0_var(--glass-rim),inset_0_0_0_0.5px_var(--glass-edge),0_8px_24px_-8px_rgb(0_0_0/0.5)]'

/** The round close button on a card's corner, shown while it is pointed at. */
function CloseButton({ onClick }: { onClick: () => void }) {
  return (
    <button
      aria-label="Close"
      title="Close"
      onClick={onClick}
      className="absolute -left-2 -top-2 grid h-6 w-6 place-items-center rounded-full bg-bg text-ink/70 shadow-[0_0_0_1px_var(--surface-strong),0_2px_6px_rgb(0_0_0/0.25)] hover:text-ink liquid:bg-[rgb(44_44_48/0.92)] liquid:text-ink/80 liquid:shadow-[inset_0_0.5px_0_var(--glass-rim),inset_0_0_0_0.5px_var(--glass-edge),0_2px_6px_rgb(0_0_0/0.4)] liquid:hover:bg-[rgb(60_60_64/0.95)] liquid:hover:text-ink"
    >
      <Icon icon={Cancel01Icon} size={12} strokeWidth={2} />
    </button>
  )
}

/**
 * One of CalmOS's own notices ("Screenshot saved"): one short line, not a message card, that wraps
 * to a second line rather than cut off a longer one ("… or click to restart now"). A click does what it offers.
 */
function NoticeLine({ banner, onDrop }: { banner: Banner; onDrop: (what?: BannerDo) => void }) {
  const [hover, setHover] = useState(false)
  return (
    <div onMouseEnter={() => setHover(true)} onMouseLeave={() => setHover(false)} className={`${CARD} rounded-[22px]`}>
      <button className="flex min-h-11 w-full items-center gap-2.5 py-2 pl-2.5 pr-4 text-left" onClick={() => onDrop({ type: 'open' })}>
        <span className="h-6 w-6 shrink-0 overflow-hidden rounded-[7px] ring-1 ring-surface-strong">
          <img src={calmIcon} className="h-full w-full scale-[1.25]" alt="" />
        </span>
        <span className="line-clamp-2 min-w-0 flex-1 text-[13.5px]">
          <span className="font-semibold">{banner.title}</span>
          {banner.body ? <span className="text-ink/60"> · {banner.body}</span> : null}
        </span>
        {banner.openLabel ? <span className="shrink-0 rounded-full bg-surface-strong px-2.5 py-1 text-[12.5px]">{banner.openLabel}</span> : null}
      </button>
      {hover ? <CloseButton onClick={() => onDrop()} /> : null}
    </div>
  )
}

function Card({
  banner,
  replying,
  onReplying,
  onDrop,
}: {
  banner: Banner
  replying: boolean
  onReplying: (on: boolean) => void
  onDrop: (what?: BannerDo) => void
}) {
  const [hover, setHover] = useState(false)
  const [text, setText] = useState('')
  const [sending, setSending] = useState(false)
  const phone = banner.phone

  const send = async () => {
    const reply = text.trim()
    if (!reply || sending) return
    setSending(true)
    const sent = await calm.invoke('banner', banner.id, { type: 'reply', text: reply })
    setSending(false)
    if (sent) onDrop()
  }

  // From phones that send more: the sender's photo, the conversation, pictures and more ways to open it.
  const rich = banner.rich
  const notif = rich?.notif
  const pictures = !!rich?.pictures
  const lead = notif && pictures ? leadPicture(notif) : undefined
  const replies = notif ? quickReplies(notif) : []
  const more = !!notif && (!!notif.canOpen || !!rich?.counterpart || !!rich?.link || replies.length > 0)
  const open = hover || replying
  const showActions = !!phone && open && (phone.canReply || phone.actions.length > 0 || more || !!lead)
  const fresh = Date.now() - banner.time < 60_000
  const title = (notif?.conversation?.group && notif.conversation.title) || banner.title

  const quickReply = async (reply: string) => {
    if (sending) return
    setSending(true)
    const sent = await calm.invoke('banner', banner.id, { type: 'reply', text: reply })
    setSending(false)
    if (sent) onDrop()
  }
  const act = (action: RichAction) => {
    void calm.invoke('banner', banner.id, { type: 'action', actionId: action.id })
    onDrop()
  }
  const openIt = (where: OpenWhere) => {
    if (!rich) return
    void calm.invoke('notifOpen', rich.phoneId, rich.notif.key, where)
    onDrop()
  }

  const appIcon = banner.icon ? (
    <img src={banner.icon} className="h-[38px] w-[38px] rounded-[10px]" alt="" />
  ) : (
    // The app icon has a margin and a black face, so it is cropped and outlined to show on the black card.
    <div className="h-[38px] w-[38px] overflow-hidden rounded-[10px] ring-1 ring-surface-strong">
      <img src={calmIcon} className="h-full w-full scale-[1.25]" alt="" />
    </div>
  )
  const iconBlock = (
    <div className="relative mt-0.5 shrink-0">
      {appIcon}
      {phone ? (
        <span className="absolute -bottom-1 -right-1 grid h-[18px] w-[18px] place-items-center rounded-full bg-ink text-bg ring-2 ring-bg liquid:ring-[rgb(30_30_33)]">
          <Icon icon={SmartPhone01Icon} size={11} strokeWidth={2} />
        </span>
      ) : null}
    </div>
  )
  return (
    <div
      onMouseEnter={() => setHover(true)}
      onMouseLeave={() => setHover(false)}
      // A phone notification's menu (main draws it, as this window is only as big as its cards): Stop banners from this app.
      onContextMenu={(e) => {
        if (!phone) return
        e.preventDefault()
        void calm.invoke('bannerMenu', banner.id)
      }}
      className={`${CARD} rounded-[22px] liquid:rounded-[24px]`}
    >
      <button className="flex w-full items-start gap-3 px-4 pb-3.5 pt-3.5 text-left" onClick={() => onDrop({ type: 'open' })}>
        {notif && pictures ? (
          <div className="mt-0.5">
            <NotifAvatar phoneId={rich?.phoneId} notif={notif} size={38} appIcon={banner.icon ? <img src={banner.icon} className="h-full w-full" alt="" /> : null} fallback={iconBlock} />
          </div>
        ) : (
          iconBlock
        )}
        <div className="min-w-0 flex-1">
          <div className="flex items-baseline gap-2 text-[12px] text-ink/50">
            <span className="min-w-0 flex-1 truncate">{phone ? `${phone.appName} · ${phone.name}` : 'CalmOS'}</span>
            <span className="shrink-0">{fresh ? 'now' : clock(banner.time)}</span>
          </div>
          <div className="truncate text-[14.5px] font-semibold">{title}</div>
          {notif?.conversation && notif.messages?.length ? (
            <div className="text-[13.5px] leading-snug text-ink/75">
              <Conversation phoneId={rich?.phoneId} notif={notif} count={open ? 3 : 2} pictures={pictures} clamp={open ? 2 : 1} />
            </div>
          ) : banner.body ? (
            <div className="line-clamp-2 text-[13.5px] leading-snug text-ink/75">{banner.body}</div>
          ) : null}
          {notif ? <NotifProgress notif={notif} /> : null}
        </div>
        {lead && !open ? <NotifPicture phoneId={rich?.phoneId} notifKey={notif!.key} imageId={lead} className="mt-0.5 h-11 w-11 shrink-0 rounded-[10px]" /> : null}
      </button>
      <AnimatePresence initial={false}>
        {showActions ? (
          <motion.div
            key="actions"
            initial={{ height: 0, opacity: 0 }}
            animate={{ height: 'auto', opacity: 1 }}
            exit={{ height: 0, opacity: 0 }}
            transition={spring}
            className="overflow-hidden"
          >
            <div className="px-4 pb-3.5 pl-[66px]">
              {lead && !replying ? (
                <NotifPicture phoneId={rich?.phoneId} notifKey={notif!.key} imageId={lead} className="mb-3 max-h-[200px] w-full rounded-[14px]" />
              ) : null}
              {replying ? (
                <ReplyField
                  value={text}
                  onChange={setText}
                  sending={sending}
                  placeholder={`Reply to ${title}`}
                  onSend={() => void send()}
                  onCancel={() => onReplying(false)}
                />
              ) : notif ? (
                <NotifButtons
                  notif={notif}
                  counterpart={rich?.counterpart ?? null}
                  link={rich?.link ?? null}
                  replies={replies}
                  disabled={sending}
                  onReply={() => onReplying(true)}
                  onQuickReply={(reply) => void quickReply(reply)}
                  onAction={act}
                  onOpen={openIt}
                />
              ) : (
                <div className="flex flex-wrap gap-2">
                  {phone?.canReply ? <Pill onClick={() => onReplying(true)}>Reply</Pill> : null}
                  {phone?.actions.map((action) => (
                    <Pill
                      key={action.id}
                      onClick={() => {
                        void calm.invoke('banner', banner.id, { type: 'action', actionId: action.id })
                        onDrop()
                      }}
                    >
                      {action.title}
                    </Pill>
                  ))}
                </div>
              )}
            </div>
          </motion.div>
        ) : null}
      </AnimatePresence>
      {hover || replying ? <CloseButton onClick={() => onDrop()} /> : null}
    </div>
  )
}

/** The reply field takes the keyboard only once it is on screen; Escape gives it back. */
function ReplyField({
  value,
  onChange,
  sending,
  placeholder,
  onSend,
  onCancel,
}: {
  value: string
  onChange: (value: string) => void
  sending: boolean
  placeholder: string
  onSend: () => void
  onCancel: () => void
}) {
  const box = useRef<HTMLDivElement>(null)
  useEffect(() => {
    // The window turns focusable a moment after the click, so focus waits a frame.
    const frame = requestAnimationFrame(() => box.current?.querySelector('input')?.focus())
    return () => cancelAnimationFrame(frame)
  }, [])
  return (
    <div ref={box} onKeyDown={(e) => e.key === 'Escape' && onCancel()}>
      <PillField
        value={value}
        onChange={onChange}
        onSubmit={onSend}
        disabled={sending}
        placeholder={placeholder}
        trailing={<RoundButton icon={ArrowUp02Icon} label="Send" size={36} active={!!value.trim()} disabled={sending} onClick={onSend} />}
      />
    </div>
  )
}
