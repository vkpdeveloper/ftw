import { ArrowUp02Icon, Cancel01Icon, SmartPhone01Icon } from '@hugeicons/core-free-icons'
import { AnimatePresence, motion } from 'motion/react'
import { useEffect, useRef, useState } from 'react'
import type { Banner, BannerDo } from '../../shared/bridge'
import { calm, clock, usePush } from '../lib/calm'
import { Icon, Pill, PillField, RoundButton, spring } from '../ui/kit'
import calmIcon from '../../../resources/icon.png'

const VISIBLE = 3
const STACK_PILL = 'rounded-full bg-bg px-3.5 py-1.5 text-[13px] text-ink/80 shadow-[0_0_0_1px_var(--surface-strong)] hover:text-ink'
const SHOW_MS = 6000
/** Long enough for a card's exit and the stack closing up, so the shrinking window never clips them. */
const SHRINK_DELAY_MS = 420

/** A banner as this window holds it: [at] is when its few seconds started. */
type Shown = Banner & { at: number }

/**
 * The banner window: newest card on top, three at most until Show more.
 * Clear all closes the stack here only; the phone keeps them.
 * Each banner leaves a few seconds after it came; hovering the stack or
 * typing a reply holds them all, and letting go gives each its full time again.
 */
export function Banners() {
  const [list, setList] = useState<Shown[]>([])
  const [hover, setHover] = useState(false)
  const [replying, setReplying] = useState<string | null>(null)
  // Show N more opens the whole stack until it empties.
  const [expanded, setExpanded] = useState(false)
  const stack = useRef<HTMLDivElement>(null)
  const count = useRef(0)
  count.current = list.length
  const held = hover || replying !== null

  usePush((event) => {
    if (event.type === 'banner') setList((all) => [{ ...event.banner, at: Date.now() }, ...all.filter((b) => b.id !== event.banner.id)])
    else if (event.type === 'bannerGone') setList((all) => all.filter((b) => b.id !== event.id))
  })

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
    const due = Math.min(...list.map((b) => b.at)) + SHOW_MS
    const timer = setTimeout(() => {
      const now = Date.now()
      for (const b of list) if (b.at + SHOW_MS <= now) void calm.invoke('banner', b.id, { type: 'close' })
      setList((all) => all.filter((b) => b.at + SHOW_MS > now))
    }, due - Date.now())
    return () => clearTimeout(timer)
  }, [list, held])

  useEffect(() => {
    const el = stack.current
    if (!el) return
    let reported = 0
    let shrink: ReturnType<typeof setTimeout> | undefined
    const report = (height: number) => {
      reported = height
      void calm.invoke('bannerHeight', height)
    }
    const observer = new ResizeObserver(() => {
      const height = count.current ? el.scrollHeight : 0
      clearTimeout(shrink)
      if (height >= reported) report(height)
      else shrink = setTimeout(() => report(count.current ? el.scrollHeight : 0), SHRINK_DELAY_MS)
    })
    observer.observe(el)
    return () => observer.disconnect()
  }, [])

  const drop = (id: string, what: BannerDo = { type: 'close' }) => {
    setList((all) => all.filter((b) => b.id !== id))
    void calm.invoke('banner', id, what)
  }

  useEffect(() => {
    if (!list.length) setExpanded(false)
  }, [list.length])

  const clearAll = () => {
    for (const b of list) void calm.invoke('banner', b.id, { type: 'close' })
    setList([])
  }
  const visible = expanded ? list.length : VISIBLE
  const hidden = list.length - visible
  return (
    <div ref={stack} className="relative flex max-h-screen flex-col items-stretch gap-2 overflow-y-auto px-4 pb-5 pt-3" onMouseEnter={() => setHover(true)} onMouseLeave={() => setHover(false)}>
      {/* popLayout takes a leaving card out of the flow at once, so the rest close up while it slides away. */}
      <AnimatePresence initial={false} mode="popLayout">
        {list.slice(0, visible).map((banner) => (
          <motion.div
            key={banner.id}
            layout
            initial={{ opacity: 0, x: 380 }}
            animate={{ opacity: 1, x: 0 }}
            exit={{ opacity: 0, x: 380 }}
            transition={spring}
          >
            <Card
              banner={banner}
              replying={replying === banner.id}
              onReplying={(on) => {
                setReplying(on ? banner.id : null)
                void calm.invoke('bannerFocus', on)
              }}
              onDrop={(what) => drop(banner.id, what)}
            />
          </motion.div>
        ))}
        {list.length > 1 ? (
          <motion.div key="more" layout initial={{ opacity: 0 }} animate={{ opacity: 1 }} exit={{ opacity: 0 }} transition={spring} className="flex justify-end gap-2">
            <button className={STACK_PILL} onClick={clearAll}>
              Clear all
            </button>
            {hidden > 0 ? (
              <button className={STACK_PILL} onClick={() => setExpanded(true)}>
                Show {hidden} more
              </button>
            ) : null}
          </motion.div>
        ) : null}
      </AnimatePresence>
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

  const showActions = !!phone && (hover || replying) && (phone.canReply || phone.actions.length > 0)
  const fresh = Date.now() - banner.time < 60_000
  return (
    <div
      onMouseEnter={() => setHover(true)}
      onMouseLeave={() => setHover(false)}
      className="relative rounded-[22px] bg-bg shadow-[0_10px_30px_rgba(0,0,0,0.35),0_0_0_1px_var(--surface-strong)]"
    >
      <button className="flex w-full items-start gap-3 px-4 pb-3.5 pt-3.5 text-left" onClick={() => onDrop({ type: 'open' })}>
        <div className="relative mt-0.5 shrink-0">
          {banner.icon ? (
            <img src={banner.icon} className="h-[38px] w-[38px] rounded-[10px]" alt="" />
          ) : (
            // The app icon has a margin and a black face, so it is cropped and outlined to show on the black card.
            <div className="h-[38px] w-[38px] overflow-hidden rounded-[10px] ring-1 ring-surface-strong">
              <img src={calmIcon} className="h-full w-full scale-[1.25]" alt="" />
            </div>
          )}
          {phone ? (
            <span className="absolute -bottom-1 -right-1 grid h-[18px] w-[18px] place-items-center rounded-full bg-ink text-bg ring-2 ring-bg">
              <Icon icon={SmartPhone01Icon} size={11} strokeWidth={2} />
            </span>
          ) : null}
        </div>
        <div className="min-w-0 flex-1">
          <div className="flex items-baseline gap-2 text-[12px] text-ink/50">
            <span className="min-w-0 flex-1 truncate">{phone ? `${phone.appName} · ${phone.name}` : 'CalmOS'}</span>
            <span className="shrink-0">{fresh ? 'now' : clock(banner.time)}</span>
          </div>
          <div className="truncate text-[14.5px] font-semibold">{banner.title}</div>
          {banner.body ? <div className="line-clamp-2 text-[13.5px] leading-snug text-ink/75">{banner.body}</div> : null}
        </div>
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
              {replying ? (
                <ReplyField
                  value={text}
                  onChange={setText}
                  sending={sending}
                  placeholder={`Reply to ${banner.title}`}
                  onSend={() => void send()}
                  onCancel={() => onReplying(false)}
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
      {hover || replying ? (
        <button
          aria-label="Close"
          title="Close"
          onClick={() => onDrop()}
          className="absolute -left-2 -top-2 grid h-6 w-6 place-items-center rounded-full bg-[#262626] text-ink/80 shadow-[0_0_0_1px_var(--surface-strong)] hover:bg-[#333] hover:text-ink"
        >
          <Icon icon={Cancel01Icon} size={12} strokeWidth={2} />
        </button>
      ) : null}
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
