import { Add01Icon, Cancel01Icon, Tick02Icon } from '@hugeicons/core-free-icons'
import { AnimatePresence, motion } from 'motion/react'
import { useState } from 'react'
import type { SyncItem, SyncKind } from '../../shared/protocol'
import { request, RequestError, timeAgo, useNow, useSnapshot } from '../lib/calm'
import { Empty, Icon, Page, PillField, RoundButton, Rise, Segmented, softSpring, spring, useToast } from '../ui/kit'

const KINDS: { value: SyncKind; label: string }[] = [
  { value: 'tasks', label: 'Tasks' },
  { value: 'spends', label: 'Spends' },
  { value: 'habits', label: 'Habits' },
  { value: 'notes', label: 'Notes' },
]

// Sync items are the phone's own models; read only the documented fields, defensively.
const str = (item: SyncItem, key: string) => (typeof item[key] === 'string' ? (item[key] as string) : undefined)
const num = (item: SyncItem, key: string) => (typeof item[key] === 'number' ? (item[key] as number) : undefined)
const bool = (item: SyncItem, key: string) => item[key] === true

const today = () => {
  const d = new Date()
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`
}

export function Lists() {
  const phone = useSnapshot().phone
  const [kind, setKind] = useState<SyncKind>('tasks')
  const toast = useToast()
  useNow(60_000)
  const cache = phone?.sync[kind]
  const editable = !!phone?.connected && phone.features.includes('sync')

  const run = async (job: () => Promise<unknown>) => {
    try {
      await job()
    } catch (error) {
      toast(
        error instanceof RequestError && error.code === 'unsupported'
          ? `The phone does not share ${kind} yet`
          : error instanceof RequestError
            ? error.message
            : 'The phone did not respond',
      )
    }
  }
  const upsert = (item: Partial<SyncItem>) => run(() => request('sync.upsert', { kind, item }))
  // Task deletes carry the task's day so the phone finds it in the right list.
  const remove = (item: SyncItem) =>
    run(() => request('sync.delete', { kind, itemId: item.id, date: kind === 'tasks' ? (str(item, 'date') ?? today()) : undefined }))

  return (
    <Page title="Lists">
      <div className="pb-2 pt-1">
        <Segmented options={KINDS} value={kind} onChange={setKind} />
      </div>
      {!editable && cache ? (
        <div className="px-1.5 pb-1 pt-2 text-[13px] text-ink/45">
          {phone?.connected ? 'The phone does not share lists.' : `Phone away. Last copy from ${timeAgo(cache.at).toLowerCase()}, read only.`}
        </div>
      ) : null}
      {editable ? <Composer kind={kind} onAdd={upsert} /> : null}
      {!cache ? (
        <Empty title={phone?.connected ? 'Loading' : 'Nothing saved here yet'} body={phone?.connected ? undefined : 'Lists show here after the phone connects once.'} />
      ) : !cache.items.length ? (
        <Empty title={`No ${kind} yet`} />
      ) : (
        <motion.div key={kind} className="pt-2">
          <AnimatePresence initial={false}>
            {sorted(kind, cache.items).map((item, index) => (
              <Rise key={item.id} index={index}>
                <ItemRow kind={kind} item={item} editable={editable} onChange={upsert} onRemove={kind === 'spends' ? undefined : remove} />
              </Rise>
            ))}
          </AnimatePresence>
          {kind === 'spends' ? <SpendTotal items={cache.items} /> : null}
        </motion.div>
      )}
    </Page>
  )
}

function sorted(kind: SyncKind, items: SyncItem[]): SyncItem[] {
  if (kind === 'tasks') return [...items].sort((a, b) => Number(bool(a, 'done')) - Number(bool(b, 'done')))
  if (kind === 'spends') return [...items].sort((a, b) => (str(b, 'day') ?? '').localeCompare(str(a, 'day') ?? '') || (num(b, 'time') ?? 0) - (num(a, 'time') ?? 0))
  if (kind === 'notes') return [...items].sort((a, b) => (num(b, 'updated') ?? 0) - (num(a, 'updated') ?? 0))
  return items
}

function Composer({ kind, onAdd }: { kind: SyncKind; onAdd: (item: Partial<SyncItem>) => Promise<void> }) {
  const [text, setText] = useState('')
  const [amount, setAmount] = useState('')
  const submit = async () => {
    const value = text.trim()
    if (kind === 'spends') {
      const n = Number(amount)
      if (!Number.isFinite(n) || n <= 0) return
      await onAdd({ amount: n, note: value || undefined })
      setAmount('')
      setText('')
      return
    }
    if (!value) return
    await onAdd(kind === 'habits' ? { name: value } : { text: value })
    setText('')
  }
  const placeholder = { tasks: 'Add a task', spends: 'What was it for?', habits: 'Add a habit', notes: 'Write a note' }[kind]
  return (
    <div className="flex gap-2 pt-2">
      {kind === 'spends' ? (
        <input
          inputMode="decimal"
          value={amount}
          onChange={(e) => setAmount(e.target.value.replace(/[^\d.]/g, ''))}
          onKeyDown={(e) => e.key === 'Enter' && void submit()}
          placeholder="Amount"
          className="selectable h-12 w-28 shrink-0 rounded-full bg-surface px-5 text-[14.5px] tabular-nums outline-none focus:bg-surface-strong"
        />
      ) : null}
      <div className="min-w-0 flex-1">
        <PillField
          value={text}
          onChange={setText}
          onSubmit={() => void submit()}
          placeholder={placeholder}
          trailing={<RoundButton icon={Add01Icon} label="Add" size={38} active={kind === 'spends' ? !!amount : !!text.trim()} onClick={() => void submit()} />}
        />
      </div>
    </div>
  )
}

function money(amount: number | undefined, currency: string | undefined) {
  if (amount === undefined) return ''
  if (currency && /^[A-Z]{3}$/.test(currency)) {
    try {
      return new Intl.NumberFormat(undefined, { style: 'currency', currency, maximumFractionDigits: 2 }).format(amount)
    } catch {
      // Unknown code: fall through to a plain number.
    }
  }
  return amount.toLocaleString(undefined, { maximumFractionDigits: 2 })
}

function ItemRow({
  kind,
  item,
  editable,
  onChange,
  onRemove,
}: {
  kind: SyncKind
  item: SyncItem
  editable: boolean
  onChange: (item: Partial<SyncItem>) => Promise<void>
  /** Absent when the phone cannot delete this kind (spends). */
  onRemove?: (item: SyncItem) => Promise<void>
}) {
  const checkable = kind === 'tasks' || kind === 'habits'
  const checked = kind === 'tasks' ? bool(item, 'done') : bool(item, 'doneToday')
  // Tasks go back whole; habits take only the fields being changed.
  const toggle = () => void onChange(kind === 'tasks' ? { ...item, done: !checked } : { id: item.id, doneToday: !checked })

  let title = ''
  let sub: string | undefined
  let trailing: string | undefined
  if (kind === 'tasks') {
    title = str(item, 'text') ?? ''
    const date = str(item, 'date')
    sub = [date && date !== today() ? date : undefined, str(item, 'time')].filter(Boolean).join(', ') || undefined
  } else if (kind === 'habits') {
    title = str(item, 'name') ?? ''
  } else if (kind === 'spends') {
    title = str(item, 'merchant') || str(item, 'remark') || str(item, 'category') || 'Spend'
    sub = [str(item, 'day') === today() ? 'Today' : str(item, 'day'), str(item, 'category'), str(item, 'merchant') ? str(item, 'remark') : undefined].filter(Boolean).join(', ') || undefined
    trailing = money(num(item, 'amount'), str(item, 'currency'))
  } else {
    title = str(item, 'text') ?? ''
    const time = num(item, 'updated')
    sub = time ? new Date(time).toLocaleString([], { day: 'numeric', month: 'short', hour: 'numeric', minute: '2-digit' }) : undefined
  }

  return (
    <div className="group flex min-h-[50px] items-center gap-3 rounded-[16px] px-2 transition-colors hover:bg-ink/[0.04]">
      {checkable ? (
        <button
          disabled={!editable}
          onClick={toggle}
          aria-label={checked ? 'Mark not done' : 'Mark done'}
          className={`grid h-[22px] w-[22px] shrink-0 place-items-center rounded-full border transition-colors ${checked ? 'border-transparent bg-ink text-bg' : 'border-ink/40'}`}
        >
          <AnimatePresence>
            {checked ? (
              <motion.span initial={{ scale: 0.4, opacity: 0 }} animate={{ scale: 1, opacity: 1 }} exit={{ scale: 0.4, opacity: 0 }} transition={spring} className="grid">
                <Icon icon={Tick02Icon} size={14} strokeWidth={2.2} />
              </motion.span>
            ) : null}
          </AnimatePresence>
        </button>
      ) : null}
      <div className="min-w-0 flex-1 py-2">
        <motion.div
          animate={{ opacity: checked && kind === 'tasks' ? 0.45 : 1 }}
          transition={softSpring}
          className={`selectable text-[15px] ${kind === 'notes' ? 'whitespace-pre-wrap break-words' : 'truncate'} ${checked && kind === 'tasks' ? 'line-through' : ''}`}
        >
          {title}
        </motion.div>
        {sub ? <div className="truncate text-[12.5px] text-ink/45">{sub}</div> : null}
      </div>
      {trailing ? <div className="shrink-0 text-[15px] tabular-nums">{trailing}</div> : null}
      {editable && onRemove ? (
        <button
          onClick={() => void onRemove(item)}
          aria-label="Delete"
          className="grid h-8 w-8 shrink-0 place-items-center rounded-full text-ink/40 opacity-0 transition-opacity hover:bg-surface hover:text-ink focus:opacity-100 group-hover:opacity-100"
        >
          <Icon icon={Cancel01Icon} size={16} />
        </button>
      ) : null}
    </div>
  )
}

function SpendTotal({ items }: { items: SyncItem[] }) {
  const day = today()
  const todays = items.filter((i) => str(i, 'day') === day)
  if (!todays.length) return null
  const total = todays.reduce((sum, i) => sum + (num(i, 'amount') ?? 0), 0)
  return (
    <div className="mt-3 flex justify-between border-t border-ink/[0.07] px-2 pt-3 text-[14px] text-ink/60">
      <span>Today</span>
      <span className="tabular-nums">{money(total, str(todays[0], 'currency'))}</span>
    </div>
  )
}
