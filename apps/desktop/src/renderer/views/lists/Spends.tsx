import { ArrowLeft01Icon, ArrowRight01Icon, Tick02Icon } from '@hugeicons/core-free-icons'
import { AnimatePresence, motion } from 'motion/react'
import { useState } from 'react'
import type { SyncItem } from '../../../shared/protocol'
import { Group, Icon, PillField, RoundButton, Rise, Row, Segmented } from '../../ui/kit'
import { num, sizeSpring, str, useNotice, useSync } from './common'

type Period = 'day' | 'week' | 'month'
const PERIODS: { value: Period; label: string }[] = [
  { value: 'day', label: 'Day' },
  { value: 'week', label: 'Week' },
  { value: 'month', label: 'Month' },
]
const PREVIOUS: Record<Period, string> = { day: 'yesterday', week: 'last week', month: 'last month' }
/** The phone's Spending page shows this many categories or merchants before "N more". */
const BREAKDOWN_LIMIT = 5
/** The phone shares this many days of spends. */
const SHARED_DAYS = 30

type Spend = { id: string; amount: number; currency?: string; category: string; merchant: string; day: string; time: number }
type Range = { start: string; end: string; label: string }

const pad = (n: number) => String(n).padStart(2, '0')
const iso = (d: Date) => `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}`
const parse = (day: string) => {
  const [y, m, d] = day.split('-').map(Number)
  return new Date(y, m - 1, d, 12)
}
const fmt = (d: Date, options: Intl.DateTimeFormatOptions) => new Intl.DateTimeFormat(undefined, options).format(d)

/** The phone's SpentsCalendar: weeks run Monday to Sunday. */
function rangeFor(period: Period, anchor: Date): Range {
  if (period === 'day') return { start: iso(anchor), end: iso(anchor), label: fmt(anchor, { weekday: 'short', month: 'short', day: 'numeric' }) }
  if (period === 'week') {
    const start = new Date(anchor)
    start.setDate(start.getDate() - ((start.getDay() + 6) % 7))
    const end = new Date(start)
    end.setDate(end.getDate() + 6)
    const short = { month: 'short', day: 'numeric' } as const
    return { start: iso(start), end: iso(end), label: `${fmt(start, short)} - ${fmt(end, short)}` }
  }
  const start = new Date(anchor.getFullYear(), anchor.getMonth(), 1, 12)
  const end = new Date(anchor.getFullYear(), anchor.getMonth() + 1, 0, 12)
  return { start: iso(start), end: iso(end), label: fmt(start, { month: 'long', year: 'numeric' }) }
}

function shift(period: Period, range: Range, steps: number): Range {
  const anchor = parse(range.start)
  if (period === 'day') anchor.setDate(anchor.getDate() + steps)
  else if (period === 'week') anchor.setDate(anchor.getDate() + steps * 7)
  else anchor.setMonth(anchor.getMonth() + steps)
  return rangeFor(period, anchor)
}

function toSpend(item: SyncItem): Spend | null {
  const amount = num(item, 'amount')
  const day = str(item, 'day')
  // A day-end check with nothing spent is saved as 0; it isn't a spend.
  if (!amount || amount <= 0 || !day) return null
  return {
    id: item.id,
    amount,
    currency: str(item, 'currency'),
    category: str(item, 'category') ?? '',
    merchant: str(item, 'merchant') ?? '',
    day,
    time: num(item, 'time') ?? 0,
  }
}

/** Whole amounts with the currency's sign, like the phone's formatAmount. */
function money(amount: number, currency?: string): string {
  if (currency && /^[A-Z]{3}$/.test(currency)) {
    try {
      return new Intl.NumberFormat(undefined, { style: 'currency', currency, maximumFractionDigits: 0, minimumFractionDigits: 0 }).format(Math.round(amount))
    } catch {
      // Unknown code: fall through to a plain number.
    }
  }
  return Math.round(amount).toLocaleString()
}

const sum = (list: Spend[]) => list.reduce((total, s) => total + s.amount, 0)

/**
 * The phone's Spending page: a period and its total against the one before,
 * where it went by category or merchant, and the latest payments.
 */
export function SpendsList({ items, editable }: { items: SyncItem[]; editable: boolean }) {
  const spends = items.map(toSpend).filter((s): s is Spend => !!s)
  const currency = spends.find((s) => s.currency)?.currency
  const [period, setPeriod] = useState<Period>('week')
  const [range, setRange] = useState(() => rangeFor('week', new Date()))
  const [byMerchant, setByMerchant] = useState(false)
  const [showAll, setShowAll] = useState(false)

  const pick = (next: Period) => {
    setPeriod(next)
    setRange(rangeFor(next, new Date()))
    setShowAll(false)
  }
  const go = (steps: number) => {
    setRange(shift(period, range, steps))
    setShowAll(false)
  }

  const inRange = (r: Range) => spends.filter((s) => s.day >= r.start && s.day <= r.end)
  const current = inRange(range)
  const total = sum(current)
  const earliest = spends.reduce<string | null>((min, s) => (!min || s.day < min ? s.day : min), null)
  const canBack = !!earliest && earliest < range.start
  const canForward = range.start < rangeFor(period, new Date()).start

  // Only the last 30 days come from the phone, so compare only when the period before is all here.
  const previous = shift(period, range, -1)
  const covered = new Date()
  covered.setDate(covered.getDate() - SHARED_DAYS)
  const before = previous.start >= iso(covered) ? sum(inRange(previous)) : 0
  const change = before > 0 ? (total - before) / before : 0
  const pct = Math.round(Math.abs(change * 100))

  const groups = new Map<string, number>()
  for (const s of current) {
    const label = byMerchant ? s.merchant.trim() || 'Unknown' : s.category.trim() || 'Other'
    groups.set(label, (groups.get(label) ?? 0) + s.amount)
  }
  const rows = [...groups].sort((a, b) => b[1] - a[1])
  const top = rows[0]?.[1] || 1
  const hidden = rows.length - BREAKDOWN_LIMIT
  const recent = [...current].sort((a, b) => b.day.localeCompare(a.day) || b.time - a.time).slice(0, 8)

  return (
    <div className="pt-3">
      <Segmented options={PERIODS} value={period} onChange={pick} />
      <div className="flex items-center pt-[18px]">
        <Arrow icon={ArrowLeft01Icon} label="Earlier" enabled={canBack} onClick={() => go(-1)} />
        <div className="min-w-0 flex-1 truncate text-center text-[13.5px] text-ink/50">{range.label}</div>
        <Arrow icon={ArrowRight01Icon} label="Later" enabled={canForward} onClick={() => go(1)} />
      </div>
      <div className="flex flex-col items-center pb-5 pt-1">
        <AnimatePresence mode="popLayout" initial={false}>
          <motion.div
            key={`${range.start}-${total}`}
            initial={{ opacity: 0, y: 8 }}
            animate={{ opacity: 1, y: 0 }}
            exit={{ opacity: 0, y: -8 }}
            transition={{ duration: 0.2 }}
            className="display truncate text-[44px] leading-tight tabular-nums"
          >
            {money(total, currency)}
          </motion.div>
        </AnimatePresence>
        {pct > 0 ? (
          <div className="text-[13.5px] text-ink/50">
            {change > 0 ? '↑' : '↓'} {pct}% vs {PREVIOUS[period]}
          </div>
        ) : null}
      </div>

      <Segmented
        options={[
          { value: 'category', label: 'Category' },
          { value: 'merchant', label: 'Merchant' },
        ]}
        value={byMerchant ? 'merchant' : 'category'}
        onChange={(v) => {
          setByMerchant(v === 'merchant')
          setShowAll(false)
        }}
      />
      {!rows.length ? (
        <div className="px-1.5 pt-4 text-[13px] text-ink/45">No payments in this period.</div>
      ) : (
        <Group>
          {rows.slice(0, showAll ? rows.length : BREAKDOWN_LIMIT).map(([label, amount], index) => (
            <Rise key={`${byMerchant}-${label}`} index={index}>
              <BarRow title={label} value={money(amount, currency)} fraction={amount / top} />
            </Rise>
          ))}
          {hidden > 0 ? <Row title={<span className="text-ink/50">{showAll ? 'Show less' : `${hidden} more`}</span>} onClick={() => setShowAll(!showAll)} /> : null}
        </Group>
      )}

      {recent.length ? (
        <Group label="Recent">
          {recent.map((s, index) => (
            <Rise key={s.id} index={index}>
              <Row
                title={s.merchant.trim() || 'Unknown'}
                sub={[s.category, fmt(parse(s.day), { weekday: 'short', day: 'numeric', month: 'short' })].filter(Boolean).join(' · ')}
                trailing={<span className="shrink-0 text-[15px] tabular-nums">{money(s.amount, currency)}</span>}
              />
            </Rise>
          ))}
        </Group>
      ) : null}

      {editable ? <AddSpend /> : null}
    </div>
  )
}

function Arrow({ icon, label, enabled, onClick }: { icon: typeof ArrowLeft01Icon; label: string; enabled: boolean; onClick: () => void }) {
  return (
    <button
      aria-label={label}
      disabled={!enabled}
      onClick={onClick}
      className="grid h-8 w-12 place-items-center rounded-full text-ink transition-colors hover:bg-ink/[0.06] disabled:text-ink/20 disabled:hover:bg-transparent"
    >
      <Icon icon={icon} size={18} />
    </button>
  )
}

/** A category or merchant with a thin bar for its share of the biggest. */
function BarRow({ title, value, fraction }: { title: string; value: string; fraction: number }) {
  return (
    <div className="px-[18px] py-3">
      <div className="flex items-center gap-3">
        <div className="min-w-0 flex-1 truncate text-[15px]">{title}</div>
        <div className="shrink-0 text-[15px] font-semibold tabular-nums">{value}</div>
      </div>
      <div className="mt-2 h-[3px] overflow-hidden rounded-full bg-ink/10">
        <motion.div
          className="h-full rounded-full bg-ink/75"
          initial={{ width: 0 }}
          animate={{ width: `${Math.min(1, Math.max(0, fraction)) * 100}%` }}
          transition={sizeSpring}
        />
      </div>
    </div>
  )
}

/** Typing a spend in, like "spent 250 food" on the phone; saved straight away. */
function AddSpend() {
  const { upsert, fail } = useSync('spends')
  const notice = useNotice()
  const [open, setOpen] = useState(false)
  const [amount, setAmount] = useState('')
  const [note, setNote] = useState('')
  const value = Number(amount)
  const valid = Number.isFinite(value) && value > 0
  const save = () => {
    if (!valid) return
    setOpen(false)
    setAmount('')
    setNote('')
    upsert({ amount: value, note: note.trim() || undefined })
      .then(() => notice('Spend saved'))
      .catch((error) => {
        setAmount(String(value))
        setNote(note)
        setOpen(true)
        fail(error)
      })
  }
  return (
    <Group>
      {open ? (
        <div className="flex gap-2 p-1.5" onKeyDown={(e) => e.key === 'Escape' && setOpen(false)}>
          <input
            autoFocus
            inputMode="decimal"
            value={amount}
            onChange={(e) => setAmount(e.target.value.replace(/[^\d.]/g, ''))}
            onKeyDown={(e) => e.key === 'Enter' && save()}
            placeholder="Amount"
            className="selectable h-12 w-28 shrink-0 rounded-full bg-surface px-5 text-[14.5px] tabular-nums outline-none focus:bg-surface-strong liquid:glass liquid:focus:bg-surface-strong"
          />
          <div className="min-w-0 flex-1">
            <PillField
              value={note}
              onChange={setNote}
              onSubmit={save}
              placeholder="What was it for?"
              trailing={<RoundButton icon={Tick02Icon} label="Save" size={38} active={valid} onClick={save} />}
            />
          </div>
        </div>
      ) : (
        <Row title="+  Add spend" onClick={() => setOpen(true)} />
      )}
    </Group>
  )
}
