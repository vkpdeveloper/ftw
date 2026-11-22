import { motion } from 'motion/react'
import { useState } from 'react'
import type { SyncKind } from '../../shared/protocol'
import { useNow, useSnapshot } from '../lib/calm'
import { AwayNote, Empty, Page, Segmented, softSpring } from '../ui/kit'
import { NoticeHost } from './lists/common'
import { HabitsList } from './lists/Habits'
import { NotesList } from './lists/Notes'
import { SpendsList } from './lists/Spends'
import { TasksList } from './lists/Tasks'

const KINDS: { value: SyncKind; label: string }[] = [
  { value: 'tasks', label: 'Tasks' },
  { value: 'spends', label: 'Spends' },
  { value: 'habits', label: 'Habits' },
  { value: 'notes', label: 'Notes' },
]

/** The tab last looked at, kept while the app runs. */
let lastKind: SyncKind = 'tasks'

export function Lists() {
  const phone = useSnapshot().phone
  const [kind, setKindState] = useState(lastKind)
  const setKind = (next: SyncKind) => {
    lastKind = next
    setKindState(next)
  }
  // Task days and "today" turn over while the view is open.
  useNow(60_000)
  const cache = phone?.sync[kind]
  const editable = !!phone?.connected && phone.features.includes('sync')

  let body
  if (!cache) {
    body = <Empty title={phone?.connected ? 'Loading' : 'Nothing saved here yet'} body={phone?.connected ? undefined : 'Lists show here after the phone connects once.'} />
  } else if (kind === 'tasks') {
    body = <TasksList items={cache.items} habits={phone?.sync.habits?.items ?? []} editable={editable} />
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
        {phone?.connected && !editable && cache ? <div className="px-1.5 pb-1 pt-2 text-[13px] text-ink/45">The phone does not share lists.</div> : null}
        <motion.div key={kind} initial={{ opacity: 0, y: 6 }} animate={{ opacity: 1, y: 0 }} transition={softSpring}>
          {body}
        </motion.div>
      </Page>
    </NoticeHost>
  )
}
