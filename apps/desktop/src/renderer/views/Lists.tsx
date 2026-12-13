import { motion } from 'motion/react'
import { useState } from 'react'
import type { SyncKind } from '../../shared/protocol'
import { useHasFeature, useNow, useSnapshotPart } from '../lib/calm'
import { AwayNote, Empty, Page, Segmented, Skeleton, softSpring } from '../ui/kit'
import { NoticeHost } from './lists/common'
import { HabitsList } from './lists/Habits'
import { NotesList } from './lists/Notes'
import { SpendsList } from './lists/Spends'
import { TasksList } from './lists/Tasks'

const KINDS: { value: SyncKind; label: string }[] = [
  { value: 'tasks', label: 'Tasks' },
  { value: 'spends', label: 'Spending' },
  { value: 'habits', label: 'Habits' },
  { value: 'notes', label: 'Notes' },
]

/** The phone's own switch for this computer, Settings > Computers > (this computer). */
const LISTS_OFF = 'To see lists here, turn on Tasks, notes, habits and spends for this computer in CalmOS on the phone: Settings > Computers, then tap this computer.'

/** The tab last looked at, kept while the app runs. */
let lastKind: SyncKind = 'tasks'
/** Opens the page on [kind] next time it mounts: the bar's notes and tasks rows. */
export function showList(kind: SyncKind) {
  lastKind = kind
}

export function Lists() {
  const sync = useSnapshotPart((s) => s.phone?.sync)
  const connected = useSnapshotPart((s) => !!s.phone?.connected)
  const editable = useHasFeature('sync')
  const [kind, setKindState] = useState(lastKind)
  const setKind = (next: SyncKind) => {
    lastKind = next
    setKindState(next)
  }
  // Task days and "today" turn over while the view is open.
  useNow(60_000)
  const cache = sync?.[kind]

  let body
  if (!cache && connected && !editable) {
    body = <Empty title="Lists are off on the phone" body={LISTS_OFF} />
  } else if (!cache && connected) {
    body = <Skeleton />
  } else if (!cache) {
    body = <Empty title="Nothing saved here yet" body="Lists show here after the phone connects once." />
  } else if (kind === 'tasks') {
    body = <TasksList items={cache.items} habits={sync?.habits?.items ?? []} editable={editable} />
  } else if (kind === 'spends') {
    body = <SpendsList items={cache.items} editable={editable} />
  } else if (kind === 'habits') {
    body = <HabitsList items={cache.items} editable={editable} />
  } else {
    body = <NotesList items={cache.items} editable={editable} />
  }

  return (
    <NoticeHost>
      <Page title="Lists">
        <AwayNote />
        <div className="pb-2 pt-1">
          <Segmented options={KINDS} value={kind} onChange={setKind} />
        </div>
        {connected && !editable && cache ? <div className="px-1.5 pb-1 pt-2 text-[13px] text-ink/45">{LISTS_OFF}</div> : null}
        <motion.div key={kind} initial={{ opacity: 0, y: 6 }} animate={{ opacity: 1, y: 0 }} transition={softSpring}>
          {body}
        </motion.div>
      </Page>
    </NoticeHost>
  )
}
