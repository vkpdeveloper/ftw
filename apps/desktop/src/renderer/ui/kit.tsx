import { HugeiconsIcon, type IconSvgElement } from '@hugeicons/react'
import { useHotkey } from '@tanstack/react-hotkeys'
import { AnimatePresence, motion } from 'motion/react'
import { createContext, useCallback, useContext, useEffect, useId, useState, type ReactNode } from 'react'
import { awayTick } from '../../shared/home'
import type { ImageKind } from '../../shared/items'
import { calm, useImageUrl, useNow, useSnapshotPart } from '../lib/calm'
import { awayLine } from '../lib/format'
import { shortcutKeys } from '../lib/shortcut'
import { Tooltip, TooltipContent, TooltipProvider, TooltipTrigger } from './Tooltip'

export const spring = { type: 'spring', stiffness: 520, damping: 38, mass: 0.9 } as const
export const softSpring = { type: 'spring', stiffness: 300, damping: 32 } as const

/** How a scroll the app makes by itself moves: at once when the system asks for reduced motion. */
export const scrollMotion = (): ScrollBehavior => (window.matchMedia('(prefers-reduced-motion: reduce)').matches ? 'auto' : 'smooth')

export function Icon({ icon, size = 20, className = '', strokeWidth = 1.5 }: { icon: IconSvgElement; size?: number; className?: string; strokeWidth?: number }) {
  return <HugeiconsIcon icon={icon} size={size} strokeWidth={strokeWidth} color="currentColor" className={className} />
}

/** A scrolling page with the big light title the phone's settings pages use. */
export function Page({ title, trailing, children, wide = false }: { title: string; trailing?: ReactNode; children: ReactNode; wide?: boolean }) {
  return (
    <div className="scroll h-full px-6 pb-32 pt-2">
      <div className={`mx-auto ${wide ? 'max-w-5xl' : 'max-w-2xl'}`}>
        <div className="flex items-end justify-between gap-4 pb-3 pt-1">
          <motion.h1
            className="display truncate text-[30px] leading-tight"
            initial={{ opacity: 0, y: 6 }}
            animate={{ opacity: 1, y: 0 }}
            transition={softSpring}
          >
            {title}
          </motion.h1>
          {trailing}
        </div>
        {children}
      </div>
    </div>
  )
}

export function GroupLabel({ children }: { children: ReactNode }) {
  return <div className="px-1.5 pb-2 pt-5 text-[13px] font-semibold text-muted">{children}</div>
}

/** Rows on a quiet rounded surface with hairline dividers, like the phone's settings cards. */
export function Group({ label, children }: { label?: string; children: ReactNode }) {
  return (
    <section>
      {label ? <GroupLabel>{label}</GroupLabel> : <div className="h-2.5" />}
      <div className="overflow-hidden rounded-[20px] bg-ink/[0.07] liquid:bg-surface liquid:glass-rim [&>*+*]:border-t [&>*+*]:border-ink/[0.07]">{children}</div>
    </section>
  )
}

export function Row({
  title,
  sub,
  trailing,
  leading,
  onClick,
  dim = false,
}: {
  title: ReactNode
  sub?: ReactNode
  trailing?: ReactNode
  leading?: ReactNode
  onClick?: () => void
  dim?: boolean
}) {
  const Tag = onClick ? 'button' : 'div'
  return (
    <Tag
      onClick={onClick}
      className={`flex min-h-[54px] w-full items-center gap-3 px-[18px] py-2.5 text-left ${onClick ? 'transition-colors hover:bg-ink/[0.04] active:bg-ink/[0.07]' : ''} ${dim ? 'opacity-50' : ''}`}
    >
      {leading}
      <div className="min-w-0 flex-1">
        <div className="truncate text-[15px]">{title}</div>
        {sub ? <div className="mt-0.5 truncate text-[12.5px] text-muted">{sub}</div> : null}
      </div>
      {trailing}
    </Tag>
  )
}

export function Switch({ checked, onChange, label }: { checked: boolean; onChange: (on: boolean) => void; label: string }) {
  return (
    <button
      role="switch"
      aria-checked={checked}
      aria-label={label}
      onClick={() => onChange(!checked)}
      className={`relative h-[26px] w-[44px] shrink-0 rounded-full border transition-colors ${checked ? 'border-transparent bg-ink' : 'border-ink/50 bg-ink/10'}`}
    >
      <motion.span
        className={`absolute top-1/2 block rounded-full ${checked ? 'bg-bg' : 'bg-ink/50'}`}
        animate={{ x: checked ? 20 : 4, width: checked ? 18 : 14, height: checked ? 18 : 14, y: '-50%' }}
        transition={spring}
      />
    </button>
  )
}

export function Pill({ children, onClick, disabled, active = false, title }: { children: ReactNode; onClick?: () => void; disabled?: boolean; active?: boolean; title?: string }) {
  return (
    <button
      title={title}
      disabled={disabled}
      onClick={onClick}
      className={`inline-flex h-9 shrink-0 items-center gap-2 rounded-full px-3.5 text-[13.5px] transition-colors disabled:opacity-40 ${active ? 'bg-ink text-bg' : 'bg-surface hover:bg-surface-strong liquid:glass liquid:hover:bg-surface-strong'}`}
    >
      {children}
    </button>
  )
}

/** A shortcut as keycaps, one per key. `quiet` is the smaller, fainter set for inline hints. */
export function Keys({ accelerator, quiet = false }: { accelerator: string; quiet?: boolean }) {
  const keys = shortcutKeys(accelerator)
  return (
    <span className={`inline-flex items-center ${quiet ? 'gap-[3px]' : 'gap-1'}`} aria-label={keys.join(' ')}>
      {keys.map((key, i) => (
        <kbd
          key={i}
          aria-hidden
          className={`inline-flex items-center justify-center rounded-[6px] font-[inherit] leading-none ${
            quiet
              ? 'h-5 min-w-5 bg-ink/[0.07] px-[5px] text-[11px] text-muted'
              : 'h-6 min-w-6 bg-ink/[0.09] px-1.5 text-[12.5px] text-ink/80 shadow-[inset_0_-1px_0_color-mix(in_srgb,var(--ink)_12%,transparent)]'
          }`}
        >
          {key}
        </kbd>
      ))}
    </span>
  )
}

export function SolidButton({ children, onClick, disabled, small = false }: { children: ReactNode; onClick?: () => void; disabled?: boolean; small?: boolean }) {
  return (
    <button
      disabled={disabled}
      onClick={onClick}
      className={`${small ? 'h-9 px-5 text-[14px]' : 'h-11 px-6 text-[15px]'} shrink-0 rounded-full bg-ink font-medium text-bg transition-opacity hover:opacity-90 disabled:opacity-35`}
    >
      {children}
    </button>
  )
}

export function GhostButton({ children, onClick }: { children: ReactNode; onClick?: () => void }) {
  return (
    <button onClick={onClick} className="h-11 rounded-full bg-surface px-6 text-[15px] transition-colors hover:bg-surface-strong liquid:glass liquid:hover:bg-surface-strong">
      {children}
    </button>
  )
}

export function RoundButton({ icon, label, onClick, active = false, size = 40, disabled }: { icon: IconSvgElement; label: string; onClick?: () => void; active?: boolean; size?: number; disabled?: boolean }) {
  return (
    <button
      title={label}
      aria-label={label}
      onClick={onClick}
      disabled={disabled}
      style={{ width: size, height: size }}
      className={`grid shrink-0 place-items-center rounded-full transition-colors disabled:opacity-35 ${active ? 'bg-ink text-bg' : 'bg-surface hover:bg-surface-strong liquid:glass liquid:hover:bg-surface-strong'}`}
    >
      <Icon icon={icon} size={Math.round(size * 0.48)} />
    </button>
  )
}

export function Segmented<T extends string>({
  options,
  value,
  onChange,
  label,
  tall = false,
}: {
  options: { value: T; label: string; icon?: IconSvgElement }[]
  value: T
  onChange: (value: T) => void
  /** Names the group for screen readers, as a heading beside it does for the eye. */
  label?: string
  /** Home's taller size, for labeled choices that sit in a card. */
  tall?: boolean
}) {
  const id = useId()
  return (
    <div role="group" aria-label={label} className={`flex gap-1 bg-surface p-1 liquid:glass ${tall ? 'rounded-[16px]' : 'rounded-[18px]'}`}>
      {options.map((option) => (
        <button
          key={option.value}
          aria-pressed={option.value === value}
          onClick={() => onChange(option.value)}
          className={`relative flex-1 px-3 text-[13.5px] transition-colors ${tall ? 'h-10 rounded-[12px]' : 'rounded-[14px] py-[7px]'} ${option.value === value ? '' : 'text-ink/60 hover:text-ink'}`}
        >
          {option.value === value ? (
            <motion.span layoutId={`seg-${id}`} className={`absolute inset-0 bg-surface-strong liquid:bg-[var(--glass-rim)] liquid:shadow-[inset_0_0.5px_0_var(--glass-rim),inset_0_0_0_0.5px_var(--glass-edge),0_1px_4px_-1px_var(--glass-shadow)] ${tall ? 'rounded-[12px]' : 'rounded-[14px]'}`} transition={spring} />
          ) : null}
          <span className="relative inline-flex items-center justify-center gap-1.5">
            {option.icon ? <Icon icon={option.icon} size={16} /> : null}
            {option.label}
          </span>
        </button>
      ))}
    </div>
  )
}

/** The dock-style pill field. */
export function PillField({
  value,
  onChange,
  onSubmit,
  placeholder,
  icon,
  autoFocus,
  disabled,
  trailing,
  small = false,
  find = false,
}: {
  value: string
  onChange: (value: string) => void
  onSubmit?: () => void
  placeholder: string
  icon?: IconSvgElement
  autoFocus?: boolean
  disabled?: boolean
  trailing?: ReactNode
  /** 40 px tall instead of 48, for a short window. */
  small?: boolean
  /** The page's search field: Cmd F (Ctrl F) focuses it ([focusFind]). */
  find?: boolean
}) {
  return (
    <label className={`flex ${small ? 'h-10' : 'h-12'} items-center gap-2.5 rounded-full bg-surface ${small ? 'pl-4 pr-1' : 'pl-5 pr-1.5'} focus-within:bg-surface-strong liquid:glass liquid:focus-within:bg-surface-strong`}>
      {icon ? <Icon icon={icon} size={19} className="shrink-0 text-ink/60" /> : null}
      <input
        className="selectable min-w-0 flex-1 bg-transparent text-[14.5px] outline-none"
        value={value}
        disabled={disabled}
        autoFocus={autoFocus}
        data-find={find || undefined}
        placeholder={placeholder}
        onChange={(e) => onChange(e.target.value)}
        onKeyDown={(e) => {
          if (e.key === 'Enter' && !e.shiftKey && onSubmit) {
            e.preventDefault()
            onSubmit()
          }
        }}
      />
      {trailing}
    </label>
  )
}

/**
 * Focuses and selects the page's search field (a PillField with find). A page
 * or tab that is just opening gets a few frames to draw it.
 */
export function focusFind(tries = 20) {
  const field = [...document.querySelectorAll<HTMLInputElement>('input[data-find]')].find((input) => input.offsetParent !== null && !input.disabled)
  if (field) {
    field.focus()
    field.select()
  } else if (tries > 0) requestAnimationFrame(() => focusFind(tries - 1))
}

export function Empty({ title, body, action }: { title: string; body?: string; action?: ReactNode }) {
  return (
    <motion.div
      initial={{ opacity: 0, y: 8 }}
      animate={{ opacity: 1, y: 0 }}
      transition={softSpring}
      className="flex flex-col items-center gap-2 px-6 py-16 text-center"
    >
      <div className="text-[17px]">{title}</div>
      {body ? <div className="max-w-sm text-[13.5px] leading-relaxed text-ink/50">{body}</div> : null}
      {action ? <div className="pt-3">{action}</div> : null}
    </motion.div>
  )
}

/**
 * A phone thumbnail or app icon on a plain tile. It loads only when scrolled
 * near, decodes off the main thread and fades in once; the tile stays when
 * the phone has none.
 */
export function PhoneImage({ kind, id, className = '' }: { kind: ImageKind; id: string; className?: string }) {
  const url = useImageUrl(kind, id)
  // One not kept yet fails while the phone is away; a new URL once it is back asks again.
  const connected = useSnapshotPart((s) => s.phone?.connected)
  const src = url && (connected ? url : `${url}?away`)
  const [shown, setShown] = useState<{ src: string; fade: boolean } | null>(null)
  const [failed, setFailed] = useState<string | null>(null)
  // Images already on disk land within a frame or two: show them at once, since fading
  // a whole grid in together costs a compositor layer per image. Slower ones fade in.
  const [mountedAt] = useState(() => performance.now())
  const fade = shown?.src === src ? (shown.fade ? 'opacity-100 transition-opacity duration-200' : '') : 'opacity-0'
  return (
    <div className={`overflow-hidden bg-surface ${className}`}>
      {src && failed !== src ? (
        <img
          src={src}
          alt=""
          draggable={false}
          loading="lazy"
          decoding="async"
          onLoad={() => setShown({ src, fade: performance.now() - mountedAt > 100 })}
          onError={() => setFailed(src)}
          className={`h-full w-full object-cover ${fade}`}
        />
      ) : null}
    </div>
  )
}

/**
 * Still placeholders in the shape of what is loading. They appear after a
 * short wait, so a quick answer never flashes them, and never animate after that.
 */
export function Skeleton({ kind = 'rows', count = 6 }: { kind?: 'rows' | 'tiles'; count?: number }) {
  const cells = Array.from({ length: count }, (_, i) => i)
  return (
    <motion.div initial={{ opacity: 0 }} animate={{ opacity: 1 }} transition={{ delay: 0.15, duration: 0.25 }} role="status" aria-busy="true">
      <span className="sr-only">Loading…</span>
      {kind === 'tiles' ? (
        <div aria-hidden="true" className="grid grid-cols-[repeat(auto-fill,minmax(150px,1fr))] gap-2 pt-2">
          {cells.map((i) => (
            <div key={i} className="aspect-square rounded-[14px] bg-surface" />
          ))}
        </div>
      ) : (
        <div aria-hidden="true" className="flex flex-col gap-1 pt-2">
          {cells.map((i) => (
            <div key={i} className="flex h-[56px] items-center gap-3 px-2">
              <div className="h-8 w-8 shrink-0 rounded-[9px] bg-surface" />
              <div className="flex flex-1 flex-col gap-2">
                <div className="h-3 rounded-full bg-surface" style={{ width: `${45 + ((i * 17) % 35)}%` }} />
                <div className="h-2.5 w-1/4 rounded-full bg-surface opacity-70" />
              </div>
            </div>
          ))}
        </div>
      )}
    </motion.div>
  )
}

/**
 * The one away line every page shows over its last copy, with a Try now that
 * skips the backoff. Ticks each second only while it counts down to the next
 * try, each minute while it says "trying now", and not at all while the
 * phone is connected.
 */
export function AwayNote() {
  const away = useSnapshotPart((s) => !!s.phone && !s.phone.connected)
  const name = useSnapshotPart((s) => s.phone?.name ?? '')
  const summary = useSnapshotPart((s) => s.phones.find((p) => p.id === s.phone?.id))
  const now = useNow(awayTick(away, summary?.nextTry, Date.now()))
  if (!away) return null
  return (
    <div className="mb-3 flex items-center gap-4 rounded-[18px] bg-ink/[0.06] py-2.5 pl-[18px] pr-2.5 liquid:bg-surface liquid:glass-rim">
      <div className="min-w-0 flex-1 text-[13.5px] text-ink/70">{awayLine(name, summary?.lastSeen ?? null, summary?.nextTry ?? null, now)}</div>
      <Pill onClick={() => void calm.invoke('tryNow')}>Try now</Pill>
    </div>
  )
}

/** List items rise in, a little staggered, then stay put. */
export function Rise({ index = 0, children, className = '' }: { index?: number; children: ReactNode; className?: string }) {
  return (
    <motion.div
      layout="position"
      className={className}
      initial={{ opacity: 0, y: 10 }}
      animate={{ opacity: 1, y: 0 }}
      exit={{ opacity: 0, height: 0, transition: { duration: 0.18 } }}
      transition={{ ...softSpring, delay: Math.min(index, 12) * 0.025 }}
    >
      {children}
    </motion.div>
  )
}

/**
 * Liquid glass only: what scrolls under a floating bar (dock, composer) blurs
 * out softly, like macOS's scroll edge. A real element rather than a z-index -1
 * ::before, which Chromium draws over the bar once a composited layer (a code
 * block that scrolls sideways, a row mid-animation) sits under it. Its parent
 * must be positioned and the bar after it `relative`.
 */
export function ScrollEdge() {
  return (
    <div
      aria-hidden
      className="pointer-events-none absolute inset-0 hidden backdrop-blur-[6px] [mask-image:linear-gradient(to_top,#000_30%,transparent)] liquid:block"
    />
  )
}

/**
 * Bottom sheet like the phone's FtwSheet: rounded top, slides up, dimmed backdrop.
 * In Liquid glass it floats clear of the window edges as a glass panel, as macOS sheets do.
 * [top]: over toasts and the pill too, for a question that can come up while one of them shows.
 */
export function Sheet({ open, onClose, title, top = false, children }: { open: boolean; onClose: () => void; title?: string; top?: boolean; children: ReactNode }) {
  // Every mounted sheet registers Escape, open or not; only the open one is enabled.
  useHotkey('Escape', onClose, { enabled: open, conflictBehavior: 'allow' })
  return (
    <AnimatePresence>
      {open ? (
        <motion.div className={`fixed inset-0 flex items-end justify-center liquid:p-3 ${top ? 'z-[60]' : 'z-40'}`} initial={{ opacity: 1 }} exit={{ opacity: 1 }}>
          <motion.div
            className="absolute inset-0 bg-black/50 liquid:rounded-[16px] liquid:bg-black/30"
            initial={{ opacity: 0 }}
            animate={{ opacity: 1 }}
            exit={{ opacity: 0 }}
            transition={{ duration: 0.2 }}
            onClick={onClose}
          />
          <motion.div
            role="dialog"
            className="scroll relative max-h-[85%] w-full max-w-xl rounded-t-[28px] bg-bg px-5 pb-6 pt-3 shadow-[0_-1px_0_var(--surface-strong)] liquid:rounded-[26px] liquid:glass-panel"
            initial={{ y: '100%' }}
            animate={{ y: 0 }}
            exit={{ y: '100%', transition: { duration: 0.22, ease: 'easeIn' } }}
            transition={{ type: 'spring', stiffness: 380, damping: 36 }}
          >
            <div className="mx-auto mb-3 h-1 w-9 rounded-full bg-ink/25" />
            {title ? <div className="display px-1 pb-3 pt-2 text-[24px]">{title}</div> : null}
            {children}
          </motion.div>
        </motion.div>
      ) : null}
    </AnimatePresence>
  )
}

/** One optional button on a toast, such as Undo; [ms] keeps the toast up longer than usual. */
export type ToastAction = { label: string; run: () => void; ms?: number }
/** [detail]: the raw words behind a plain message, behind a Details hint on the toast. */
type Toast = { id: number; text: string; action?: ToastAction; detail?: string }
const ToastContext = createContext<(text: string, action?: ToastAction, detail?: string) => void>(() => {})
export const useToast = () => useContext(ToastContext)

/** How long a toast stays; one with a button stays a little longer. */
export const TOAST_MS = 2600
export const ACTION_TOAST_MS = 4000

/** One dark pill above the dock, like FtwToast. [above] sits over it: what stays up longer than a toast. A page with a strip of its own above the dock lifts both with --toast-lift. */
export function ToastHost({ children, above }: { children: ReactNode; above?: ReactNode }) {
  const [toast, setToast] = useState<Toast | null>(null)
  // Reading the details holds the toast.
  const [reading, setReading] = useState(false)
  const show = useCallback((text: string, action?: ToastAction, detail?: string) => {
    setReading(false)
    setToast({ id: Date.now(), text, action, detail })
  }, [])
  useEffect(() => {
    if (!toast || reading) return
    const timer = setTimeout(() => setToast(null), toast.action ? (toast.action.ms ?? ACTION_TOAST_MS) : toast.detail ? ACTION_TOAST_MS : TOAST_MS)
    return () => clearTimeout(timer)
  }, [toast, reading])
  return (
    <ToastContext.Provider value={show}>
      {children}
      <div className="pointer-events-none fixed inset-x-0 bottom-[calc(86px+var(--toast-lift,0px))] z-50 flex flex-col items-center gap-2 px-5">
        {above}
        <AnimatePresence>
          {toast ? (
            <motion.div
              key={toast.id}
              initial={{ opacity: 0, y: 12, scale: 0.98 }}
              animate={{ opacity: 1, y: 0, scale: 1 }}
              exit={{ opacity: 0, y: 8 }}
              transition={spring}
              className="flex max-w-md items-center gap-5 rounded-full bg-[#1c1c1e] px-[22px] py-3.5 text-[14px] text-white shadow-lg liquid:glass-panel liquid:text-ink"
            >
              <span className="min-w-0 truncate" title={toast.text}>
                {toast.text}
              </span>
              {toast.detail ? (
                <TooltipProvider delayDuration={0}>
                  <Tooltip onOpenChange={setReading}>
                    <TooltipTrigger asChild>
                      <button className="pointer-events-auto -my-1 shrink-0 text-[13px] opacity-60 hover:opacity-100">Details</button>
                    </TooltipTrigger>
                    <TooltipContent>{toast.detail}</TooltipContent>
                  </Tooltip>
                </TooltipProvider>
              ) : null}
              {toast.action ? (
                <button
                  className="pointer-events-auto -my-1 shrink-0 font-semibold hover:opacity-80"
                  onClick={() => {
                    toast.action?.run()
                    setToast(null)
                  }}
                >
                  {toast.action.label}
                </button>
              ) : null}
            </motion.div>
          ) : null}
        </AnimatePresence>
      </div>
    </ToastContext.Provider>
  )
}
