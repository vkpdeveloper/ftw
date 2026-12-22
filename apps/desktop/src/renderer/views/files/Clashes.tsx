import { File01Icon, Folder01Icon } from '@hugeicons/core-free-icons'
import { useEffect, useRef, useState } from 'react'
import type { Clash, ClashPick, Named } from '../../../shared/clashes'
import { bytesLabel, shortDate } from '../../lib/format'
import { GhostButton, Icon, Sheet, SolidButton } from '../../ui/kit'

export interface ClashQuestion {
  clashes: Clash[]
  /** The folder they go to, as people read it. */
  to: string
  /** Where a replaced one goes: the phone's Trash or this computer's. Null for a phone that can't replace. */
  trash: 'phone' | 'computer' | null
  answer: (picks: ClashPick[] | null) => void
}

const LABEL: Record<ClashPick, string> = { replace: 'Replace', keep: 'Keep both', skip: 'Skip' }

const facts = (x: Named) => [x.dir ? 'Folder' : bytesLabel(x.size), x.modified ? shortDate(x.modified) : ''].filter(Boolean).join(', ')

/** Asks what to do with files whose names are taken where they go. Null as an answer calls the whole thing off. */
export function ClashSheet({ question }: { question: ClashQuestion | null }) {
  const [picks, setPicks] = useState<ClashPick[]>([])
  // What it asked stays drawn while the sheet slides away.
  const last = useRef(question)
  if (question) last.current = question
  const q = last.current
  useEffect(() => {
    if (question) setPicks(question.clashes.map(() => 'keep'))
  }, [question])
  if (!q) return null
  const { clashes, to, trash, answer } = q
  const choices: ClashPick[] = trash ? ['replace', 'keep', 'skip'] : ['keep', 'skip']
  const one = clashes.length === 1 ? clashes[0] : null
  const replaced = trash === 'phone' ? 'The old one goes to the phone’s Trash' : 'The old one goes to this computer’s Trash'
  return (
    <Sheet top open={!!question} onClose={() => answer(null)} title={one ? `${one.coming.name} is already in ${to}` : `${clashes.length} names are already in ${to}`}>
      {one ? (
        <>
          <div className="grid grid-cols-2 gap-2">
            <Side label="There now" file={one.there} />
            <Side label="Coming in" file={one.coming} />
          </div>
          {trash ? <div className="px-1 pt-3 text-[13px] text-muted">{replaced} if you replace it.</div> : null}
          <div className="flex justify-end gap-2 pt-5">
            <GhostButton onClick={() => answer(['skip'])}>{LABEL.skip}</GhostButton>
            {trash ? <GhostButton onClick={() => answer(['replace'])}>{LABEL.replace}</GhostButton> : null}
            <SolidButton onClick={() => answer(['keep'])}>{LABEL.keep}</SolidButton>
          </div>
        </>
      ) : (
        <>
          <div className="flex items-center justify-between gap-3 pb-2 pl-1">
            <span className="text-[13.5px] text-ink/60">For all of them</span>
            <Choice label="For all of them" choices={choices} value={picks.every((p) => p === picks[0]) ? (picks[0] ?? null) : null} onPick={(pick) => setPicks(clashes.map(() => pick))} />
          </div>
          <div className="scroll max-h-[min(340px,45vh)] rounded-[18px] bg-ink/[0.045] py-1">
            {clashes.map((clash, i) => (
              <div key={clash.coming.name} className="flex items-center gap-3 py-2 pl-3.5 pr-2">
                <Icon icon={clash.coming.dir ? Folder01Icon : File01Icon} size={20} className="shrink-0 text-ink/60" />
                <span className="min-w-0 flex-1">
                  <span className="block truncate text-[13.5px]" title={clash.coming.name}>
                    {clash.coming.name}
                  </span>
                  <span className="mt-0.5 grid grid-cols-[auto_minmax(0,1fr)] gap-x-2 text-[12px] leading-[17px] text-muted">
                    <span>There now</span>
                    <span className="truncate">{facts(clash.there)}</span>
                    <span>Coming in</span>
                    <span className="truncate">{facts(clash.coming)}</span>
                  </span>
                </span>
                <Choice label={clash.coming.name} choices={choices} value={picks[i] ?? 'keep'} onPick={(pick) => setPicks((all) => all.map((p, at) => (at === i ? pick : p)))} />
              </div>
            ))}
          </div>
          <div className="flex items-center justify-between gap-3 pt-4">
            <span className="min-w-0 pl-1 text-[12.5px] text-muted">{picks.includes('replace') ? `${replaced.replace('one goes', 'ones go')}.` : ''}</span>
            <div className="flex shrink-0 gap-2">
              <GhostButton onClick={() => answer(null)}>Cancel</GhostButton>
              <SolidButton onClick={() => answer(picks)}>Continue</SolidButton>
            </div>
          </div>
        </>
      )}
    </Sheet>
  )
}

function Side({ label, file }: { label: string; file: Named }) {
  return (
    <div className="min-w-0 rounded-[16px] bg-ink/[0.045] px-4 py-3">
      <div className="text-[12px] text-muted">{label}</div>
      <div className="truncate pt-0.5 text-[14px]">{facts(file)}</div>
    </div>
  )
}

function Choice({ label, choices, value, onPick }: { label: string; choices: ClashPick[]; value: ClashPick | null; onPick: (pick: ClashPick) => void }) {
  return (
    <div role="group" aria-label={label} className="flex shrink-0 items-center gap-0.5 rounded-full bg-surface p-0.5">
      {choices.map((pick) => (
        <button
          key={pick}
          aria-pressed={pick === value}
          onClick={() => onPick(pick)}
          className={`h-7 rounded-full px-2.5 text-[12.5px] transition-colors ${pick === value ? 'bg-ink text-bg' : 'text-ink/65 hover:text-ink'}`}
        >
          {LABEL[pick]}
        </button>
      ))}
    </div>
  )
}
