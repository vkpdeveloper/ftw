import { ArrowDown01Icon } from '@hugeicons/core-free-icons'
import type { IconSvgElement } from '@hugeicons/react'
import { AnimatePresence, motion } from 'motion/react'
import { createContext, useCallback, useContext, useEffect, useRef, useState, type ReactNode } from 'react'
import type { SyncItem, SyncKind } from '../../../shared/protocol'
import { request, RequestError } from '../../lib/calm'
import { Icon, spring, useToast } from '../../ui/kit'

// Sync items are the phone's own models; read only the documented fields, defensively.
export const str = (item: SyncItem, key: string) => (typeof item[key] === 'string' ? (item[key] as string) : undefined)
export const num = (item: SyncItem, key: string) => (typeof item[key] === 'number' ? (item[key] as number) : undefined)
export const bool = (item: SyncItem, key: string) => item[key] === true

// Compose springs as motion ones: damping = 2 x ratio x sqrt(stiffness).
/** Rows growing in and folding away (ratio 0.9, medium-low). */
export const sizeSpring = { type: 'spring', stiffness: 400, damping: 36 } as const
/** Rows sliding into place and fold chevrons (ratio 0.82, medium-low). */
export const offsetSpring = { type: 'spring', stiffness: 400, damping: 33 } as const
/** A pressed row or pill (ratio 0.6, medium). */
export const pressSpring = { type: 'spring', stiffness: 1500, damping: 46 } as const
/** FastOutSlowIn. */
export const standard = [0.4, 0, 0.2, 1] as const

/** What the lists send to the phone; failures become the phone's words in a toast. */
export function useSync(kind: SyncKind) {
  const toast = useToast()
  const fail = useCallback(
    (error: unknown) =>
      toast(
        error instanceof RequestError && error.code === 'unsupported'
          ? `The phone does not share ${kind} yet`
          : error instanceof RequestError
            ? error.message
            : 'The phone did not respond',
      ),
    [kind, toast],
  )
  const upsert = useCallback((item: Partial<SyncItem>) => request('sync.upsert', { kind, item }).then((r) => r.item), [kind])
  const remove = useCallback((itemId: string, date?: string) => request('sync.delete', { kind, itemId, date }), [kind])
  return { upsert, remove, fail }
}

/**
 * Local changes shown before the phone confirms them, so a tick or a fill
 * plays the moment it is clicked. A patch drops once the phone's list agrees
 * (or the item is gone); a failed request drops it right away.
 */
export function usePatches<T extends { id: string }>(items: T[]) {
  const [patches, setPatches] = useState<Record<string, Partial<T>>>({})
  useEffect(() => {
    setPatches((current) => {
      const left = Object.entries(current).filter(([id, patch]) => {
        const item = items.find((i) => i.id === id)
        return item && Object.entries(patch).some(([key, value]) => item[key as keyof T] !== value)
      })
      return left.length === Object.keys(current).length ? current : Object.fromEntries(left)
    })
  }, [items])
  const merged = items.map((item) => (patches[item.id] ? { ...item, ...patches[item.id] } : item))
  const patch = useCallback((id: string, fields: Partial<T>) => setPatches((p) => ({ ...p, [id]: { ...p[id], ...fields } })), [])
  const drop = useCallback(
    (id: string) =>
      setPatches((p) => {
        const { [id]: _, ...rest } = p
        return rest
      }),
    [],
  )
  return { items: merged, patch, drop }
}

/** Ids of rows playing their way out; each clears once the phone's list no longer has it. */
export function useLeaving(ids: string[]) {
  const [leaving, setLeaving] = useState<Set<string>>(new Set())
  useEffect(() => {
    setLeaving((current) => {
      const left = [...current].filter((id) => ids.includes(id))
      return left.length === current.size ? current : new Set(left)
    })
  }, [ids])
  const add = useCallback((id: string) => setLeaving((s) => new Set(s).add(id)), [])
  const back = useCallback(
    (id: string) =>
      setLeaving((s) => {
        const next = new Set(s)
        next.delete(id)
        return next
      }),
    [],
  )
  return { leaving, add, back }
}

type Notice = { id: number; text: string; action?: { label: string; run: () => void } }
const NoticeContext = createContext<(text: string, action?: Notice['action']) => void>(() => {})
/** The phone's FtwToast with an action, like "Task deleted, Undo". */
export const useNotice = () => useContext(NoticeContext)

export function NoticeHost({ children }: { children: ReactNode }) {
  const [notice, setNotice] = useState<Notice | null>(null)
  const show = useCallback((text: string, action?: Notice['action']) => setNotice({ id: Date.now(), text, action }), [])
  useEffect(() => {
    if (!notice) return
    const timer = setTimeout(() => setNotice(null), notice.action ? 4000 : 2600)
    return () => clearTimeout(timer)
  }, [notice])
  return (
    <NoticeContext.Provider value={show}>
      {children}
      <div className="pointer-events-none fixed inset-x-0 bottom-[86px] z-50 flex justify-center px-5">
        <AnimatePresence>
          {notice ? (
            <motion.div
              key={notice.id}
              initial={{ opacity: 0, y: 12, scale: 0.98 }}
              animate={{ opacity: 1, y: 0, scale: 1 }}
              exit={{ opacity: 0, y: 8 }}
              transition={spring}
              className="pointer-events-auto flex max-w-md items-center gap-4 rounded-full bg-[#1c1c1e] py-1.5 pl-[22px] pr-1.5 text-[14px] text-white shadow-lg"
            >
              <span className="py-2">{notice.text}</span>
              {notice.action ? (
                <button
                  onClick={() => {
                    notice.action?.run()
                    setNotice(null)
                  }}
                  className="rounded-full px-4 py-2 font-semibold transition-colors hover:bg-white/10"
                >
                  {notice.action.label}
                </button>
              ) : (
                <span className="w-2" />
              )}
            </motion.div>
          ) : null}
        </AnimatePresence>
      </div>
    </NoticeContext.Provider>
  )
}

/** "Done 3" or "Later 2", with a chevron that turns as the fold opens and closes. */
export function FoldToggle({ label, open, onToggle, inset = 50 }: { label: string; open: boolean; onToggle: () => void; inset?: number }) {
  return (
    <button
      onClick={onToggle}
      aria-expanded={open}
      style={{ paddingLeft: inset }}
      className="flex items-center gap-1.5 rounded-[12px] pb-2 pr-3 pt-3 text-[13px] font-semibold text-ink/45 transition-colors hover:text-ink/70"
    >
      {label}
      <motion.span className="grid" animate={{ rotate: open ? 180 : 0 }} transition={{ type: 'spring', stiffness: 400, damping: 32 }}>
        <Icon icon={ArrowDown01Icon} size={16} strokeWidth={2} />
      </motion.span>
    </button>
  )
}

/** A fold's body: grows open from the top and folds back up. */
export function Fold({ open, children, className = '' }: { open: boolean; children: ReactNode; className?: string }) {
  return (
    <AnimatePresence initial={false}>
      {open ? (
        <motion.div
          className={`overflow-hidden ${className}`}
          initial={{ height: 0, opacity: 0 }}
          animate={{ height: 'auto', opacity: 1, transition: { height: sizeSpring, opacity: { duration: 0.2 } } }}
          exit={{ height: 0, opacity: 0, transition: { height: sizeSpring, opacity: { duration: 0.15 } } }}
        >
          {children}
        </motion.div>
      ) : null}
    </AnimatePresence>
  )
}

/** A small, faint section label: "Habits", "Tasks". */
export function ListLabel({ children, className = '' }: { children: ReactNode; className?: string }) {
  return <div className={`text-[12px] font-semibold text-ink/40 ${className}`}>{children}</div>
}

/** One action in an options sheet, like the phone's SheetAction. */
export function SheetAction({ icon, label, onClick }: { icon: IconSvgElement; label: string; onClick: () => void }) {
  return (
    <button onClick={onClick} className="flex h-[54px] w-full items-center gap-4 rounded-[16px] px-3 text-left text-[15.5px] transition-colors hover:bg-ink/[0.06]">
      <Icon icon={icon} size={21} className="text-ink/70" />
      {label}
    </button>
  )
}

/** Press-and-hold with the mouse, like a long press on the phone. Right-click and the menu key do the same. */
export function useHold(onHold: () => void, ms = 450) {
  const timer = useRef<ReturnType<typeof setTimeout>>(undefined)
  const held = useRef(false)
  const cancel = () => clearTimeout(timer.current)
  return {
    /** True right after a hold, so the click that ends it does nothing. */
    consumeHeld: () => {
      const was = held.current
      held.current = false
      return was
    },
    handlers: {
      onPointerDown: (e: React.PointerEvent) => {
        if (e.button !== 0) return
        held.current = false
        timer.current = setTimeout(() => {
          held.current = true
          onHold()
        }, ms)
      },
      onPointerUp: cancel,
      onPointerLeave: cancel,
      onContextMenu: (e: React.MouseEvent) => {
        e.preventDefault()
        cancel()
        onHold()
      },
    },
  }
}
