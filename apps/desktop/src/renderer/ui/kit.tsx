import { HugeiconsIcon, type IconSvgElement } from '@hugeicons/react'
import { AnimatePresence, motion } from 'motion/react'
import { createContext, useCallback, useContext, useEffect, useId, useState, type ReactNode } from 'react'
import { shortcutKeys } from '../lib/shortcut'

export const spring = { type: 'spring', stiffness: 520, damping: 38, mass: 0.9 } as const
export const softSpring = { type: 'spring', stiffness: 300, damping: 32 } as const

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
  return <div className="px-1.5 pb-2 pt-5 text-[13px] font-semibold text-ink/45">{children}</div>
}

/** Rows on a quiet rounded surface with hairline dividers, like the phone's settings cards. */
export function Group({ label, children }: { label?: string; children: ReactNode }) {
  return (
    <section>
      {label ? <GroupLabel>{label}</GroupLabel> : <div className="h-2.5" />}
      <div className="overflow-hidden rounded-[20px] bg-ink/[0.07] [&>*+*]:border-t [&>*+*]:border-ink/[0.07]">{children}</div>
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
        {sub ? <div className="mt-0.5 truncate text-[12.5px] text-ink/45">{sub}</div> : null}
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
      className={`inline-flex h-9 shrink-0 items-center gap-2 rounded-full px-3.5 text-[13.5px] transition-colors disabled:opacity-40 ${active ? 'bg-ink text-bg' : 'bg-surface hover:bg-surface-strong'}`}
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
              ? 'h-5 min-w-5 bg-ink/[0.07] px-[5px] text-[11px] text-ink/45'
              : 'h-6 min-w-6 bg-ink/[0.09] px-1.5 text-[12.5px] text-ink/80 shadow-[inset_0_-1px_0_color-mix(in_srgb,var(--ink)_12%,transparent)]'
          }`}
        >
          {key}
        </kbd>
      ))}
    </span>
  )
}

export function SolidButton({ children, onClick, disabled }: { children: ReactNode; onClick?: () => void; disabled?: boolean }) {
  return (
    <button
      disabled={disabled}
      onClick={onClick}
      className="h-11 rounded-full bg-ink px-6 text-[15px] font-medium text-bg transition-opacity hover:opacity-90 disabled:opacity-35"
    >
      {children}
    </button>
  )
}

export function GhostButton({ children, onClick }: { children: ReactNode; onClick?: () => void }) {
  return (
    <button onClick={onClick} className="h-11 rounded-full bg-surface px-6 text-[15px] transition-colors hover:bg-surface-strong">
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
      className={`grid shrink-0 place-items-center rounded-full transition-colors disabled:opacity-35 ${active ? 'bg-ink text-bg' : 'bg-surface hover:bg-surface-strong'}`}
    >
      <Icon icon={icon} size={Math.round(size * 0.48)} />
    </button>
  )
}

export function Segmented<T extends string>({ options, value, onChange }: { options: { value: T; label: string }[]; value: T; onChange: (value: T) => void }) {
  const id = useId()
  return (
    <div className="flex gap-1 rounded-[18px] bg-surface p-1">
      {options.map((option) => (
        <button
          key={option.value}
          onClick={() => onChange(option.value)}
          className={`relative flex-1 rounded-[14px] px-3 py-[7px] text-[13.5px] transition-colors ${option.value === value ? '' : 'text-ink/60 hover:text-ink'}`}
        >
          {option.value === value ? (
            <motion.span layoutId={`seg-${id}`} className="absolute inset-0 rounded-[14px] bg-surface-strong" transition={spring} />
          ) : null}
          <span className="relative">{option.label}</span>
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
}: {
  value: string
  onChange: (value: string) => void
  onSubmit?: () => void
  placeholder: string
  icon?: IconSvgElement
  autoFocus?: boolean
  disabled?: boolean
  trailing?: ReactNode
}) {
  return (
    <label className="flex h-12 items-center gap-2.5 rounded-full bg-surface pl-5 pr-1.5 focus-within:bg-surface-strong">
      {icon ? <Icon icon={icon} size={19} className="shrink-0 text-ink/60" /> : null}
      <input
        className="selectable min-w-0 flex-1 bg-transparent text-[14.5px] outline-none"
        value={value}
        disabled={disabled}
        autoFocus={autoFocus}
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

/** Bottom sheet like the phone's FtwSheet: rounded top, slides up, dimmed backdrop. */
export function Sheet({ open, onClose, title, children }: { open: boolean; onClose: () => void; title?: string; children: ReactNode }) {
  useEffect(() => {
    if (!open) return
    const onKey = (e: KeyboardEvent) => e.key === 'Escape' && onClose()
    window.addEventListener('keydown', onKey)
    return () => window.removeEventListener('keydown', onKey)
  }, [open, onClose])
  return (
    <AnimatePresence>
      {open ? (
        <motion.div className="fixed inset-0 z-40 flex items-end justify-center" initial={{ opacity: 1 }} exit={{ opacity: 1 }}>
          <motion.div
            className="absolute inset-0 bg-black/50"
            initial={{ opacity: 0 }}
            animate={{ opacity: 1 }}
            exit={{ opacity: 0 }}
            transition={{ duration: 0.2 }}
            onClick={onClose}
          />
          <motion.div
            role="dialog"
            className="scroll relative max-h-[85%] w-full max-w-xl rounded-t-[28px] bg-bg px-5 pb-6 pt-3 shadow-[0_-1px_0_var(--surface-strong)]"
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

type Toast = { id: number; text: string }
const ToastContext = createContext<(text: string) => void>(() => {})
export const useToast = () => useContext(ToastContext)

/** One dark pill above the dock, like FtwToast. */
export function ToastHost({ children }: { children: ReactNode }) {
  const [toast, setToast] = useState<Toast | null>(null)
  const show = useCallback((text: string) => setToast({ id: Date.now(), text }), [])
  useEffect(() => {
    if (!toast) return
    const timer = setTimeout(() => setToast(null), 2600)
    return () => clearTimeout(timer)
  }, [toast])
  return (
    <ToastContext.Provider value={show}>
      {children}
      <div className="pointer-events-none fixed inset-x-0 bottom-[86px] z-50 flex justify-center px-5">
        <AnimatePresence>
          {toast ? (
            <motion.div
              key={toast.id}
              initial={{ opacity: 0, y: 12, scale: 0.98 }}
              animate={{ opacity: 1, y: 0, scale: 1 }}
              exit={{ opacity: 0, y: 8 }}
              transition={spring}
              className="max-w-md rounded-full bg-[#1c1c1e] px-[22px] py-3.5 text-[14px] text-white shadow-lg"
            >
              {toast.text}
            </motion.div>
          ) : null}
        </AnimatePresence>
      </div>
    </ToastContext.Provider>
  )
}
