import { Add01Icon, ArrowRight02Icon, Delete02Icon, PencilEdit02Icon, Tick02Icon } from '@hugeicons/core-free-icons'
import { AnimatePresence, motion } from 'motion/react'
import { useEffect, useMemo, useRef, useState, type ReactNode } from 'react'
import type { SyncItem } from '../../../shared/protocol'
import { RequestError } from '../../lib/calm'
import { parseTaskLine, taskDay, taskWhen } from '../../lib/taskLine'
import { ContextMenu, ContextMenuContent, ContextMenuItem, ContextMenuSeparator, ContextMenuTrigger } from '../../ui/ContextMenu'
import { Empty, PillField, RoundButton, scrollMotion, Sheet, useToast } from '../../ui/kit'
import {
  bool,
  Fold,
  FoldToggle,
  ListLabel,
  num,
  offsetSpring,
  pressSpring,
  SheetAction,
  sizeSpring,
  standard,
  str,
  useHold,
  useLeaving,
  useNotice,
  usePatches,
  useSync,
} from './common'

/** The phone's TasksRepository.MAX_TASKS_PER_DAY. */
const MAX_PER_DAY = 8
/** A task just checked stays put this long, so its tick and strike play out before it folds into Done. */
const DONE_LINGER_MS = 650
const STRIKE_MS = 340

type Task = { id: string; text: string; done: boolean; time?: string; date: string; order: number }

function toTask(item: SyncItem, today: string): Task | null {
  const text = str(item, 'text')
  // Rows rolled over to a later day are history on the phone and never shown.
  if (!text || str(item, 'rolledTo')) return null
  const date = str(item, 'date')
  return { id: item.id, text, done: bool(item, 'done'), time: str(item, 'time'), date: taskDay.isValid(date) ? date : today, order: num(item, 'order') ?? 0 }
}

type Habit = { id: string; name: string; doneToday: boolean; canTapToday: boolean }

/** Habits on today's list, like the phone's home: switched on, started, and due on this weekday. */
function habitsToday(items: SyncItem[], today: string): Habit[] {
  const weekday = taskDay.weekday(today)
  return items
    .filter((h) => h.enabled !== false && (str(h, 'startDate') ?? '') <= today)
    .filter((h) => !Array.isArray(h.daysOfWeek) || h.daysOfWeek.includes(weekday))
    .sort((a, b) => (num(a, 'order') ?? 0) - (num(b, 'order') ?? 0))
    .map((h) => ({ id: h.id, name: str(h, 'name') ?? '', doneToday: bool(h, 'doneToday'), canTapToday: bool(h, 'canTapToday') }))
}

/**
 * Today's tasks the way the phone's Tasks view lays them out: the date,
 * today's habits as pills, open tasks with the current one lifted, then a
 * "Done N" fold and a "Later N" fold grouped by day.
 */
export function TasksList({ items, habits, editable }: { items: SyncItem[]; habits: SyncItem[]; editable: boolean }) {
  const today = taskDay.today()
  const { upsert, remove, fail } = useSync('tasks')
  const habitSync = useSync('habits')
  const toast = useToast()
  const notice = useNotice()

  const parsed = useMemo(() => items.map((i) => toTask(i, today)).filter((t): t is Task => !!t), [items, today])
  const tasks = usePatches(parsed)
  const ids = useMemo(() => parsed.map((t) => t.id), [parsed])
  const { leaving, add: leave, back } = useLeaving(ids)
  const habitRows = usePatches(useMemo(() => habitsToday(habits, today), [habits, today]))

  const [draft, setDraft] = useState('')
  const [editing, setEditing] = useState<{ task: Task; before: string } | null>(null)
  const [held, setHeld] = useState<Task | null>(null)
  const [doneOpen, setDoneOpen] = useState(false)
  const [laterOpen, setLaterOpen] = useState(false)
  const [lingering, setLingering] = useState<Set<string>>(new Set())
  // Rows on screen as the view opens stagger in; anything that appears later springs in instead.
  const [settled, setSettled] = useState(false)
  useEffect(() => setSettled(true), [])
  const field = useRef<HTMLDivElement>(null)
  const laterToggle = useRef<HTMLDivElement>(null)
  const showLater = () => {
    setLaterOpen(true)
    laterToggle.current?.scrollIntoView({ behavior: scrollMotion(), block: 'start' })
  }

  const todays = tasks.items.filter((t) => t.date <= today).sort((a, b) => a.order - b.order)
  const open = todays.filter((t) => (!t.done || lingering.has(t.id)) && !leaving.has(t.id))
  const done = todays.filter((t) => t.done && !lingering.has(t.id) && !leaving.has(t.id))
  const nowId = open.find((t) => !t.done)?.id
  const later = groupByDay(tasks.items.filter((t) => t.date > today && !leaving.has(t.id)))
  const laterCount = later.reduce((n, [, day]) => n + day.length, 0)
  const full = todays.length >= MAX_PER_DAY

  const fullMessage = (date: string) => `${taskWhen.day(date, today)} already has ${MAX_PER_DAY} tasks`
  const failFor = (date: string) => (error: unknown) =>
    error instanceof RequestError && error.code === 'busy' ? toast(fullMessage(date)) : fail(error)

  const toggle = (task: Task) => {
    const next = !task.done
    if (next) {
      setLingering((s) => new Set(s).add(task.id))
      setTimeout(() => setLingering((s) => new Set([...s].filter((id) => id !== task.id))), DONE_LINGER_MS)
    }
    tasks.patch(task.id, { done: next })
    upsert({ id: task.id, date: task.date, done: next }).catch((error) => {
      tasks.drop(task.id)
      fail(error)
    })
  }

  const toggleHabit = (habit: Habit) => {
    if (!habit.doneToday && !habit.canTapToday) return
    habitRows.patch(habit.id, { doneToday: !habit.doneToday })
    habitSync.upsert({ id: habit.id, doneToday: !habit.doneToday }).catch((error) => {
      habitRows.drop(habit.id)
      habitSync.fail(error)
    })
  }

  /** Adds the task to [to], then takes it off its own day. Undo puts it back. */
  const move = async (task: Task, to: string, time = task.time) => {
    leave(task.id)
    try {
      const moved = await upsert({ text: task.text, date: to, time })
      await remove(task.id, task.date)
      notice(`Moved to ${taskWhen.where(to, time, today)}`, {
        label: 'Undo',
        run: () => void remove(moved.id, to).then(() => upsert({ text: task.text, date: task.date, time: task.time })).catch(failFor(task.date)),
      })
    } catch (error) {
      back(task.id)
      failFor(to)(error)
    }
  }

  const del = (task: Task) => {
    leave(task.id)
    remove(task.id, task.date)
      .then(() =>
        notice('Task deleted', { label: 'Undo', run: () => void upsert({ text: task.text, date: task.date, time: task.time }).catch(failFor(task.date)) }),
      )
      .catch((error) => {
        back(task.id)
        fail(error)
      })
  }

  const submit = () => {
    const text = draft.trim()
    if (!text) return
    const line = parseTaskLine(text)
    if (editing) {
      const { task, before } = editing
      setEditing(null)
      setDraft(before)
      // A day typed into the edit moves the task there, keeping its time unless a new one was typed.
      if (line.date && line.date !== task.date) void move({ ...task, text: line.text }, line.date, line.time ?? task.time)
      else upsert({ id: task.id, date: task.date, text: line.text, time: line.time }).catch(fail)
      return
    }
    const date = line.date ?? today
    setDraft('')
    upsert({ text: line.text, date, time: line.time })
      .then(() => {
        // Tasks for another day don't appear in today's list, so say where they went.
        if (date !== today) notice(`Added to ${taskWhen.where(date, line.time, today)}`, { label: 'View', run: showLater })
      })
      .catch((error) => {
        setDraft((d) => d || text)
        failFor(date)(error)
      })
  }

  // A task picked from the right-click menu to edit, started once the menu lets go of focus.
  const editAfterMenu = useRef<Task | null>(null)
  const startEdit = (task: Task) => {
    setHeld(null)
    setEditing({ task, before: editing ? editing.before : draft })
    setDraft(task.text)
    field.current?.querySelector('input')?.focus()
  }
  const cancelEdit = () => {
    if (!editing) return
    setDraft(editing.before)
    setEditing(null)
  }

  const row = (task: Task, now = false) => (
    <ContextMenu>
      <ContextMenuTrigger asChild disabled={!editable}>
        <div>
          <TaskRow
            task={task}
            now={now}
            editing={editing?.task.id === task.id}
            editable={editable}
            onToggle={() => toggle(task)}
            onHold={() => setHeld(task)}
          />
        </div>
      </ContextMenuTrigger>
      {/* Edit starts once the menu has closed and let go of focus, or the field would lose it at once. */}
      <ContextMenuContent
        onCloseAutoFocus={(e) => {
          e.preventDefault()
          const next = editAfterMenu.current
          editAfterMenu.current = null
          if (next) startEdit(next)
        }}
      >
        <ContextMenuItem onSelect={() => (editAfterMenu.current = task)}>Edit</ContextMenuItem>
        <ContextMenuItem onSelect={() => void move(task, task.date <= today ? taskDay.addDays(today, 1) : today)}>
          {task.date <= today ? 'Move to tomorrow' : 'Move to today'}
        </ContextMenuItem>
        <ContextMenuSeparator />
        <ContextMenuItem onSelect={() => del(task)}>Delete</ContextMenuItem>
      </ContextMenuContent>
    </ContextMenu>
  )

  return (
    <div>
      {editable ? (
        <div ref={field} className="pt-2" onKeyDown={(e) => e.key === 'Escape' && cancelEdit()}>
          <PillField
            value={draft}
            onChange={setDraft}
            onSubmit={submit}
            placeholder={full && !editing ? 'Finish a task to add more' : 'Type your task'}
            trailing={<RoundButton icon={editing ? Tick02Icon : Add01Icon} label={editing ? 'Save' : 'Add'} size={38} active={!!draft.trim()} onClick={submit} />}
          />
        </div>
      ) : null}

      <div className="px-3 pt-5 text-[13px] text-ink/50">{taskWhen.heading(today)}</div>

      {habitRows.items.length ? (
        <div className="px-3">
          <ListLabel className="pb-2.5 pt-[22px]">Habits</ListLabel>
          <div className="flex flex-wrap gap-2">
            {habitRows.items.map((habit) => (
              <HabitPill key={habit.id} habit={habit} editable={editable} onClick={() => toggleHabit(habit)} />
            ))}
          </div>
        </div>
      ) : null}

      {!todays.length && !laterCount ? (
        <Empty title="No tasks yet" />
      ) : (
        <div className="pt-6">
          {todays.length ? <ListLabel className="px-3 pb-1">Tasks</ListLabel> : null}
          <AnimatePresence>
            {open.map((task, index) => (
              <TaskMotion key={task.id} stagger={!settled} index={index}>
                {row(task, task.id === nowId)}
              </TaskMotion>
            ))}
          </AnimatePresence>

          <Appear show={done.length > 0}>
            <FoldToggle label={`Done ${done.length}`} open={doneOpen} onToggle={() => setDoneOpen(!doneOpen)} />
          </Appear>
          <Fold open={doneOpen && done.length > 0}>
            <AnimatePresence initial={false}>
              {done.map((task) => (
                <TaskMotion key={task.id} stagger={false} index={0}>
                  {row(task)}
                </TaskMotion>
              ))}
            </AnimatePresence>
          </Fold>

          <Appear show={laterCount > 0}>
            <div ref={laterToggle} className="scroll-mt-4" />
            <FoldToggle label={`Later ${laterCount}`} open={laterOpen} onToggle={() => setLaterOpen(!laterOpen)} />
          </Appear>
          {/* Dimmer than today's: in view, but not today's work. */}
          <Fold open={laterOpen && laterCount > 0} className="opacity-70">
            {later.map(([date, dayTasks]) => (
              <div key={date}>
                <div className="pb-0.5 pl-[50px] pt-3.5 text-[12px] font-semibold text-ink/60">{taskWhen.day(date, today)}</div>
                <AnimatePresence initial={false}>
                  {dayTasks.map((task) => (
                    <TaskMotion key={task.id} stagger={false} index={0}>
                      {row(task)}
                    </TaskMotion>
                  ))}
                </AnimatePresence>
              </div>
            ))}
          </Fold>
        </div>
      )}

      <Sheet open={!!held} onClose={() => setHeld(null)} title={held?.text}>
        {held ? (
          <div className="pb-2">
            <SheetAction icon={PencilEdit02Icon} label="Edit" onClick={() => startEdit(held)} />
            <SheetAction
              icon={ArrowRight02Icon}
              label={held.date <= today ? 'Move to tomorrow' : 'Move to today'}
              onClick={() => {
                setHeld(null)
                void move(held, held.date <= today ? taskDay.addDays(today, 1) : today)
              }}
            />
            <SheetAction
              icon={Delete02Icon}
              label="Delete"
              onClick={() => {
                setHeld(null)
                del(held)
              }}
            />
          </div>
        ) : null}
      </Sheet>
    </div>
  )
}

function groupByDay(tasks: Task[]): [string, Task[]][] {
  const days = new Map<string, Task[]>()
  for (const task of [...tasks].sort((a, b) => a.date.localeCompare(b.date) || a.order - b.order)) {
    days.set(task.date, [...(days.get(task.date) ?? []), task])
  }
  return [...days]
}

/** Fold lines fade and grow in when they first have something, and fold away when empty. */
function Appear({ show, children }: { show: boolean; children: ReactNode }) {
  return (
    <AnimatePresence initial={false}>
      {show ? (
        <motion.div
          initial={{ opacity: 0, height: 0 }}
          animate={{ opacity: 1, height: 'auto', transition: { height: sizeSpring, opacity: { duration: 0.2 } } }}
          exit={{ opacity: 0, height: 0, transition: { height: sizeSpring, opacity: { duration: 0.15 } } }}
        >
          {children}
        </motion.div>
      ) : null}
    </AnimatePresence>
  )
}

/**
 * A row's way in and out. Rows there as the view opens slide up a little,
 * staggered; a new one grows in from the top and slides up from below; a
 * leaving one shrinks, fades and folds its space away.
 */
function TaskMotion({ stagger, index, children }: { stagger: boolean; index: number; children: ReactNode }) {
  const [first] = useState(stagger)
  const delay = Math.min(index * 0.04, 0.24)
  return (
    <motion.div
      initial={first ? { opacity: 0, y: 22 } : { opacity: 0, height: 0, y: 44 }}
      animate={{
        opacity: 1,
        height: 'auto',
        y: 0,
        scale: 1,
        transition: first
          ? { y: { duration: 0.36, delay, ease: standard }, opacity: { duration: 0.26, delay } }
          : { height: sizeSpring, y: offsetSpring, opacity: { duration: 0.2, delay: 0.06 } },
      }}
      exit={{ opacity: 0, scale: 0.9, height: 0, transition: { scale: { duration: 0.2 }, opacity: { duration: 0.16 }, height: sizeSpring } }}
    >
      {children}
    </motion.div>
  )
}

/**
 * A round box and the task beside it. The whole row toggles; holding it opens
 * its options, right-click opens the same as a menu. The current task sits on a
 * soft surface that glides from row to row as tasks are checked.
 */
function TaskRow({
  task,
  now,
  editing,
  editable,
  onToggle,
  onHold,
}: {
  task: Task
  now: boolean
  editing: boolean
  editable: boolean
  onToggle: () => void
  onHold: () => void
}) {
  const hold = useHold(onHold)
  const alpha = editing ? 0.3 : task.done ? 0.35 : now ? 1 : 0.75
  const fade = { duration: STRIKE_MS / 1000, ease: standard }
  return (
    <motion.button
      type="button"
      role="checkbox"
      aria-checked={task.done}
      disabled={!editable}
      whileTap={{ scale: 0.96 }}
      transition={pressSpring}
      onClick={() => !hold.consumeHeld() && onToggle()}
      {...(editable ? hold.handlers : {})}
      className={`flex w-full items-start gap-[14px] rounded-[18px] px-3 py-2.5 text-left transition-colors duration-300 ${now ? 'bg-surface liquid:glass-rim' : 'bg-transparent enabled:hover:bg-ink/[0.04]'}`}
    >
      <TaskCheck done={task.done} />
      <motion.span initial={false} animate={{ opacity: alpha }} transition={fade} className="line-clamp-2 min-w-0 flex-1 break-words text-[16.5px] leading-6">
        {/* Drawn, not text-decoration, so the strike can sweep across each line in turn. */}
        <span
          style={{
            backgroundImage: 'linear-gradient(currentColor, currentColor)',
            backgroundRepeat: 'no-repeat',
            backgroundPosition: '0 55%',
            backgroundSize: `${task.done ? 100 : 0}% 1.5px`,
            transition: `background-size ${STRIKE_MS}ms cubic-bezier(0.4, 0, 0.2, 1)`,
          }}
        >
          {task.text}
        </span>
      </motion.span>
      {task.time ? (
        <motion.span initial={false} animate={{ opacity: alpha * 0.55 }} transition={fade} className="shrink-0 pt-[3px] text-[12.5px] tabular-nums">
          {taskWhen.time(task.time)}
        </motion.span>
      ) : null}
    </motion.button>
  )
}

/** Checking fills the ring from the centre with a little overshoot, then draws the tick; unchecking runs back quickly. */
function TaskCheck({ done }: { done: boolean }) {
  return (
    <svg width={24} height={24} viewBox="0 0 24 24" className="shrink-0 overflow-visible" aria-hidden>
      <motion.circle
        cx={12}
        cy={12}
        r={11.25}
        fill="none"
        stroke="currentColor"
        strokeWidth={1.5}
        initial={false}
        animate={{ opacity: done ? 0 : 0.45 }}
        transition={{ duration: done ? 0.2 : 0.16 }}
      />
      <motion.circle
        cx={12}
        cy={12}
        fill="currentColor"
        fillOpacity={0.6}
        initial={false}
        animate={{ r: done ? 12 : 0 }}
        transition={done ? { type: 'spring', stiffness: 400, damping: 20 } : { duration: 0.16, ease: standard }}
      />
      <motion.path
        d="M6.96 12.48 L10.56 15.84 L17.28 8.88"
        fill="none"
        stroke="var(--bg)"
        strokeWidth={2}
        strokeLinecap="round"
        strokeLinejoin="round"
        initial={false}
        animate={{ pathLength: done ? 1 : 0, opacity: done ? 1 : 0 }}
        transition={done ? { duration: 0.22, delay: 0.09, ease: standard } : { duration: 0.1 }}
      />
    </svg>
  )
}

/** A habit due today: outlined until marked, then filled with ink, the fill blending in as one motion. */
function HabitPill({ habit, editable, onClick }: { habit: Habit; editable: boolean; onClick: () => void }) {
  return (
    <motion.button
      type="button"
      role="checkbox"
      aria-checked={habit.doneToday}
      disabled={!editable}
      whileTap={{ scale: 0.94 }}
      transition={pressSpring}
      onClick={onClick}
      className={`max-w-full truncate rounded-full border-[1.5px] px-[15px] py-[7px] text-[13.5px] font-semibold transition-colors duration-[220ms] ${
        habit.doneToday ? 'border-transparent bg-ink text-bg' : 'border-ink/[0.28] text-ink/85 enabled:hover:border-ink/50 liquid:border-transparent liquid:glass liquid:enabled:hover:bg-surface-strong'
      }`}
    >
      {habit.name}
    </motion.button>
  )
}
