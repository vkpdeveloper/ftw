import { motion } from 'motion/react'
import { useState } from 'react'
import { canTextBack } from '../../shared/buildshares'
import { useUnshared } from '../lib/buildshares'
import { calm, request, useSnapshotPart } from '../lib/calm'
import { useLiquid } from '../lib/look'
import { spring } from '../ui/kit'

/** Small always-on-top card for a ringing phone. Main hides the window when the call stops ringing. */
export function CallPopup() {
  const call = useSnapshotPart((s) => s.phone?.call)
  const [busy, setBusy] = useState(false)
  // In Liquid glass the window is the card on native glass, which cannot slide with the page.
  const liquid = useLiquid()
  const act = (t: 'call.answer' | 'call.decline') => {
    setBusy(true)
    void request(t, {}).finally(() => setBusy(false))
  }
  const who = call?.name || call?.number || 'Unknown number'
  // A phone whose build can't share texts gets no Text back.
  const textTo = canTextBack(useUnshared()) ? call?.number : undefined
  return (
    <div className="p-2 liquid:p-0">
      <motion.div
        initial={liquid ? false : { opacity: 0, y: -10, scale: 0.98 }}
        animate={{ opacity: 1, y: 0, scale: 1 }}
        transition={spring}
        className="drag flex h-[108px] items-center gap-3 rounded-[24px] bg-bg px-5 shadow-[0_10px_30px_rgba(0,0,0,0.35),0_0_0_1px_var(--surface-strong)] liquid:bg-[var(--page)] liquid:glass-rim"
      >
        <div className="min-w-0 flex-1">
          <div className="no-drag text-[12.5px] text-ink/50">
            Ringing
            {textTo ? (
              <>
                {' · '}
                <button onClick={() => void calm.invoke('textBack', textTo, call?.name || undefined)} className="text-ink/85 hover:text-ink">
                  Text back
                </button>
              </>
            ) : null}
          </div>
          <div className="truncate text-[18px]">{who}</div>
          {call?.name && call.number ? <div className="truncate text-[12.5px] text-ink/45">{call.number}</div> : null}
        </div>
        <div className="no-drag flex gap-2">
          <button disabled={busy} onClick={() => act('call.decline')} className="h-10 rounded-full bg-surface px-4 text-[14px] hover:bg-surface-strong disabled:opacity-40 liquid:glass liquid:hover:bg-surface-strong">
            Decline
          </button>
          <button disabled={busy} onClick={() => act('call.answer')} className="h-10 rounded-full bg-ink px-4 text-[14px] font-medium text-bg hover:opacity-90 disabled:opacity-40">
            Answer
          </button>
        </div>
      </motion.div>
    </div>
  )
}
