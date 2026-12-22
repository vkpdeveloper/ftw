import { AlertCircleIcon, Cancel01Icon, CheckmarkCircle02Icon } from '@hugeicons/core-free-icons'
import { AnimatePresence, motion } from 'motion/react'
import { percent, showLabel, shownWork, workWords, type FileWork } from '../../shared/filework'
import { calm, useSnapshotPart } from '../lib/calm'
import { Icon, spring } from './kit'

const R = 9
const ROUND = 2 * Math.PI * R

/** The part that is done, as a ring; a check or a warning in its place at the end. */
function Mark({ work }: { work: FileWork }) {
  if (work.state === 'done') return <Icon icon={CheckmarkCircle02Icon} size={22} />
  if (work.state === 'failed') return <Icon icon={AlertCircleIcon} size={22} />
  return (
    <svg width={22} height={22} viewBox="0 0 22 22" className="-rotate-90" aria-hidden>
      <circle cx={11} cy={11} r={R} fill="none" stroke="currentColor" strokeWidth={2} opacity={0.22} />
      {work.state === 'running' ? (
        <circle cx={11} cy={11} r={R} fill="none" stroke="currentColor" strokeWidth={2} strokeLinecap="round" strokeDasharray={ROUND} strokeDashoffset={ROUND * (1 - Math.max(0.02, work.progress))} className="transition-[stroke-dashoffset] duration-150 ease-linear" />
      ) : null}
    </svg>
  )
}

/**
 * What is happening with phone files, on every page: a copy, a download or
 * files going up, with how far it is, Stop, and how it ended. Its progress
 * comes several times a second and renders only this.
 */
export function WorkPill() {
  const list = useSnapshotPart((s) => s.work)
  const os = useSnapshotPart((s) => s.os)
  const work = shownWork(list)
  const more = list.filter((w) => w.state === 'running' && w !== work).length
  const words = work ? workWords(work) : null
  const button = 'pointer-events-auto -my-1 shrink-0 rounded-full px-3 py-1 text-[13px] font-medium transition-colors'
  return (
    <AnimatePresence>
      {work && words ? (
        <motion.div
          key="work"
          role="status"
          layout="position"
          initial={{ opacity: 0, y: 12, scale: 0.98 }}
          animate={{ opacity: 1, y: 0, scale: 1 }}
          exit={{ opacity: 0, y: 8 }}
          transition={spring}
          className="flex h-12 max-w-[min(560px,100%)] items-center gap-3 rounded-full bg-[#1c1c1e] pl-3.5 pr-2.5 text-[14px] text-white shadow-lg liquid:glass-panel liquid:text-ink"
        >
          <span className="shrink-0">
            <Mark work={work} />
          </span>
          <span className="flex min-w-0 items-baseline gap-[0.3em] pr-1.5" title={[words.before, words.name, words.after].filter(Boolean).join(' ')}>
            {words.before ? <span className="shrink-0">{words.before}</span> : null}
            <span className="min-w-0 truncate">{words.name}</span>
            {/* Only long words need a limit, to leave the name some room; short ones would be cut by it. */}
            {words.after ? <span className={`min-w-0 shrink-0 truncate opacity-60 ${words.after.length > 24 ? 'max-w-[60%]' : ''}`}>{words.after}</span> : null}
          </span>
          {work.state === 'running' ? (
            <>
              <span className="shrink-0 tabular-nums opacity-60">
                {percent(work)}%{more ? `, ${more} more` : ''}
              </span>
              <button aria-label="Stop" title="Stop" onClick={() => void calm.invoke('stopWork', work.id)} className="pointer-events-auto grid h-8 w-8 shrink-0 place-items-center rounded-full bg-white/10 transition-colors hover:bg-white/20 liquid:bg-ink/10 liquid:hover:bg-ink/20">
                <Icon icon={Cancel01Icon} size={14} strokeWidth={2} />
              </button>
            </>
          ) : work.path ? (
            <button onClick={() => void calm.invoke('showWork', work.id)} className={`${button} bg-white/10 hover:bg-white/20 liquid:bg-ink/10 liquid:hover:bg-ink/20`}>
              {showLabel(os)}
            </button>
          ) : null}
        </motion.div>
      ) : null}
    </AnimatePresence>
  )
}
