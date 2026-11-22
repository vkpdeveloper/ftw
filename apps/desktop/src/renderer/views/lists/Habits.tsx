import { ArrowRight01Icon, Tick02Icon } from '@hugeicons/core-free-icons'
import { AnimatePresence, motion } from 'motion/react'
import { useState } from 'react'
import type { SyncItem } from '../../../shared/protocol'
import { Empty, GhostButton, Group, Icon, PillField, RoundButton, Rise, Row, Sheet, SolidButton } from '../../ui/kit'
import { num, str, useLeaving, useSync } from './common'

/** The phone's HabitDefinition.MAX_ENABLED. */
const MAX_ON_HOME = 5
const SHORT_DAYS = ['Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat', 'Sun']

/** The phone's HabitLine.daysLabel. */
function daysLabel(days: number[]): string {
  const set = [...new Set(days)].sort()
  const key = set.join()
  if (set.length === 7) return 'Every day'
  if (key === '1,2,3,4,5') return 'Weekdays'
  if (key === '6,7') return 'Weekends'
  if (set.length === 6) return `Every day but ${SHORT_DAYS[[1, 2, 3, 4, 5, 6, 7].find((d) => !set.includes(d))! - 1]}`
  return set.map((d) => SHORT_DAYS[d - 1]).join(', ')
}

const daysCount = (n: number) => (n === 1 ? '1 day' : `${n} days`)

function subtitle(habit: SyncItem): string {
  const days = Array.isArray(habit.daysOfWeek) ? habit.daysOfWeek.filter((d): d is number => typeof d === 'number') : []
  const base = daysCount(num(habit, 'doneDays') ?? 0)
  return days.length === 7 || !days.length ? base : `${base} · ${daysLabel(days).toLowerCase()}`
}

/** The phone's Habits page: habits on home, then the ones switched off, then a row to add one. */
export function HabitsList({ items, editable }: { items: SyncItem[]; editable: boolean }) {
  const { upsert, remove, fail } = useSync('habits')
  const { leaving, add: leave, back } = useLeaving(items.map((h) => h.id))
  const [adding, setAdding] = useState(false)
  const [name, setName] = useState('')
  const [open, setOpen] = useState<SyncItem | null>(null)

  const shown = items.filter((h) => !leaving.has(h.id)).sort((a, b) => (num(a, 'order') ?? 0) - (num(b, 'order') ?? 0))
  const on = shown.filter((h) => h.enabled !== false)
  const off = shown.filter((h) => h.enabled === false)

  const add = () => {
    const value = name.trim()
    if (!value) return
    setName('')
    setAdding(false)
    upsert({ name: value }).catch((error) => {
      setName(value)
      setAdding(true)
      fail(error)
    })
  }

  const rows = (list: SyncItem[], dim = false) => (
    <AnimatePresence initial={false}>
      {list.map((habit, index) => (
        <Rise key={habit.id} index={index}>
          <Row
            title={str(habit, 'name')}
            sub={subtitle(habit)}
            dim={dim}
            onClick={editable ? () => setOpen(habit) : undefined}
            trailing={editable ? <Icon icon={ArrowRight01Icon} size={18} className="text-ink/35" /> : undefined}
          />
        </Rise>
      ))}
    </AnimatePresence>
  )

  return (
    <div>
      {!shown.length && !adding ? <Empty title="No habits yet" /> : null}
      {on.length ? <Group label="On home">{rows(on)}</Group> : null}
      {off.length ? <Group label="Off">{rows(off, true)}</Group> : null}
      {editable ? (
        <Group>
          {adding ? (
            <motion.div initial={{ opacity: 0 }} animate={{ opacity: 1 }} className="p-1.5" onKeyDown={(e) => e.key === 'Escape' && setAdding(false)}>
              <PillField
                value={name}
                onChange={setName}
                onSubmit={add}
                placeholder="Habit name"
                autoFocus
                trailing={<RoundButton icon={Tick02Icon} label="Add" size={38} active={!!name.trim()} onClick={add} />}
              />
            </motion.div>
          ) : (
            <Row title="+  New habit" onClick={() => setAdding(true)} />
          )}
        </Group>
      ) : null}
      {shown.length ? (
        <div className="px-1.5 pt-3 text-[13px] text-ink/45">
          {on.length >= MAX_ON_HOME ? `${on.length} of ${MAX_ON_HOME} on home. New ones start off.` : `Up to ${MAX_ON_HOME} can be on home.`}
        </div>
      ) : null}

      <HabitSheet
        habit={open}
        onClose={() => setOpen(null)}
        onRename={(habit, value) => upsert({ id: habit.id, name: value }).catch(fail)}
        onDelete={(habit) => {
          leave(habit.id)
          remove(habit.id).catch((error) => {
            back(habit.id)
            fail(error)
          })
        }}
      />
    </div>
  )
}

/** Name and delete for one habit, like the phone's habit page; deleting asks first. */
function HabitSheet({
  habit,
  onClose,
  onRename,
  onDelete,
}: {
  habit: SyncItem | null
  onClose: () => void
  onRename: (habit: SyncItem, name: string) => void
  onDelete: (habit: SyncItem) => void
}) {
  const [name, setName] = useState('')
  const [confirming, setConfirming] = useState(false)
  const [shownFor, setShownFor] = useState<string | null>(null)
  if (habit && shownFor !== habit.id) {
    setShownFor(habit.id)
    setName(str(habit, 'name') ?? '')
    setConfirming(false)
  }
  const current = str(habit ?? { id: '' }, 'name') ?? ''
  const save = () => {
    const value = name.trim()
    if (habit && value && value !== current) onRename(habit, value)
    onClose()
  }
  return (
    <Sheet
      open={!!habit}
      onClose={() => {
        setShownFor(null)
        onClose()
      }}
      title={confirming ? `Delete ${current}?` : current}
    >
      {habit && !confirming ? (
        <div className="flex flex-col gap-3 pb-2">
          <PillField
            value={name}
            onChange={setName}
            onSubmit={save}
            placeholder="Name"
            trailing={<RoundButton icon={Tick02Icon} label="Save" size={38} active={!!name.trim() && name.trim() !== current} onClick={save} />}
          />
          <button onClick={() => setConfirming(true)} className="h-12 rounded-[16px] px-3 text-left text-[15px] text-ink/50 transition-colors hover:bg-ink/[0.06]">
            Delete habit
          </button>
        </div>
      ) : habit ? (
        <div className="flex justify-end gap-2 pb-2">
          <GhostButton onClick={() => setConfirming(false)}>Cancel</GhostButton>
          <SolidButton
            onClick={() => {
              onDelete(habit)
              setShownFor(null)
              onClose()
            }}
          >
            Delete
          </SolidButton>
        </div>
      ) : null}
    </Sheet>
  )
}
