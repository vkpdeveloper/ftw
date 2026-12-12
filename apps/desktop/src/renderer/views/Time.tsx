import { motion } from 'motion/react'
import { useEffect, useState } from 'react'
import type { DesktopDay } from '../../shared/bridge'
import { calm, useHasFeature, useRequest, useSnapshotPart } from '../lib/calm'
import { barLabel, minutesLabel } from '../lib/format'
import { Group, Page, Row, softSpring } from '../ui/kit'

const DAYS = 7

function lastDates(n: number): string[] {
  const out: string[] = []
  for (let i = n - 1; i >= 0; i--) {
    const d = new Date()
    d.setDate(d.getDate() - i)
    out.push(`${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`)
  }
  return out
}

type Top = { name: string; minutes: number }

function top(entries: Top[], limit = 6): Top[] {
  const sums = new Map<string, number>()
  for (const e of entries) sums.set(e.name, (sums.get(e.name) ?? 0) + e.minutes)
  return [...sums].map(([name, minutes]) => ({ name, minutes })).sort((a, b) => b.minutes - a.minutes).slice(0, limit)
}

export function Time() {
  const showPhone = useSnapshotPart((s) => s.phones.length > 0)
  const activityNote = useSnapshotPart((s) => s.notes.activity)
  const connected = useSnapshotPart((s) => !!s.phone?.connected)
  const hasPhone = useHasFeature('screentime')
  const [phoneDays] = useRequest('screentime.days', hasPhone ? { days: DAYS } : null)
  const [desk, setDesk] = useState<DesktopDay[]>([])
  useEffect(() => {
    const load = () => void calm.invoke('desktopTime', DAYS).then(setDesk)
    load()
    const timer = setInterval(load, 60_000)
    return () => clearInterval(timer)
  }, [])

  const dates = lastDates(DAYS)
  const phoneList = phoneDays.state === 'ready' ? phoneDays.data.days : []
  const rows = dates.map((date) => {
    const p = phoneList.find((d) => d.date === date)?.apps.reduce((s, a) => s + a.minutes, 0) ?? 0
    const c = desk.find((d) => d.date === date)?.apps.reduce((s, a) => s + a.minutes, 0) ?? 0
    return { date, phone: p, computer: c }
  })
  // Headroom over the tallest day for the value above its bar.
  const max = Math.max(60, ...rows.map((r) => r.phone + r.computer)) * 1.25
  const phoneTotal = rows.reduce((s, r) => s + r.phone, 0)
  const deskTotal = rows.reduce((s, r) => s + r.computer, 0)
  const today = rows[rows.length - 1]
  const week = [`${minutesLabel(Math.round(deskTotal))} on the computer`, ...(showPhone ? [`${minutesLabel(Math.round(phoneTotal))} on the phone`] : [])]
  const phoneTop = top(phoneList.flatMap((d) => d.apps.map((a) => ({ name: a.label, minutes: a.minutes }))))
  const deskTop = top(desk.flatMap((d) => d.apps))

  return (
    <Page title="Screen time">
      <div className="flex flex-wrap items-end gap-x-8 gap-y-2 pt-2">
        <Total label="Computer" minutes={today.computer} dot="bg-ink/40" />
        {showPhone ? <Total label="Phone" minutes={today.phone} dot="bg-ink" /> : null}
        <div className="pb-1.5 text-[13.5px] text-ink/45 liquid:text-ink/60">This week: {week.join(', ')}</div>
      </div>
      <div className="mt-5 flex h-[180px] items-end gap-2.5 rounded-[20px] bg-ink/[0.07] px-4 pb-3 pt-5 liquid:bg-surface liquid:glass-rim">
        {rows.map((r, i) => {
          const day = new Date(`${r.date}T12:00:00`)
          const today = i === rows.length - 1
          return (
            <div key={r.date} className="flex h-full min-w-0 flex-1 flex-col items-center gap-2" title={`${r.date}: phone ${minutesLabel(r.phone)}, computer ${minutesLabel(r.computer)}`}>
              <div className="flex w-full max-w-[38px] flex-1 flex-col justify-end gap-[3px]">
                <div className="pb-1 text-center text-[11.5px] tabular-nums text-ink/50 liquid:text-ink/65">{barLabel(r.phone + r.computer)}</div>
                <motion.div
                  className="w-full rounded-[6px] bg-ink"
                  initial={{ height: 0 }}
                  animate={{ height: `${(r.phone / max) * 100}%` }}
                  transition={{ ...softSpring, delay: i * 0.03 }}
                />
                <motion.div
                  // A few minutes on the computer still shows as a sliver.
                  className={`w-full rounded-[6px] bg-ink/40 ${r.computer > 0 ? 'min-h-[4px]' : ''}`}
                  initial={{ height: 0 }}
                  animate={{ height: `${(r.computer / max) * 100}%` }}
                  transition={{ ...softSpring, delay: i * 0.03 + 0.02 }}
                />
              </div>
              <div className={`text-[11.5px] ${today ? 'text-ink' : 'text-ink/45 liquid:text-ink/60'}`}>{today ? 'Today' : day.toLocaleDateString([], { weekday: 'short' })}</div>
            </div>
          )
        })}
      </div>
      {activityNote ? <div className="px-1.5 pt-3 text-[13px] text-ink/45">{activityNote}</div> : null}
      {showPhone && !hasPhone ? (
        <div className="px-1.5 pt-3 text-[13px] text-ink/45">{connected ? 'The phone does not share screen time.' : 'Phone time shows when the phone is back.'}</div>
      ) : null}
      <div className="grid gap-x-6 sm:grid-cols-2">
        <TopList label="On this computer" items={deskTop} empty="Counting starts now" />
        {showPhone ? <TopList label="On the phone" items={phoneTop} empty="Nothing yet" /> : null}
      </div>
    </Page>
  )
}

function Total({ label, minutes, dot }: { label: string; minutes: number; dot: string }) {
  return (
    <div>
      <div className="flex items-center gap-2 text-[13px] text-ink/50 liquid:text-ink/65">
        <span className={`h-2 w-2 rounded-full ${dot}`} />
        {label}, today
      </div>
      <div className="display text-[28px] tabular-nums">{minutesLabel(Math.round(minutes))}</div>
    </div>
  )
}

function TopList({ label, items, empty }: { label: string; items: Top[]; empty: string }) {
  return (
    <Group label={label}>
      {items.length ? (
        items.map((item) => <Row key={item.name} title={item.name} trailing={<span className="tabular-nums text-ink/60">{minutesLabel(Math.round(item.minutes))}</span>} />)
      ) : (
        <Row title={<span className="text-ink/45">{empty}</span>} />
      )}
    </Group>
  )
}
