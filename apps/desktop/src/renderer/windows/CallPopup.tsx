import { motion } from 'motion/react'
import { useState } from 'react'
import { calm, request, useSnapshot } from '../lib/calm'
import { spring } from '../ui/kit'

/** Small always-on-top card for a ringing phone. Main hides the window when the call stops ringing. */
export function CallPopup() {
  const call = useSnapshot().phone?.call
  const [busy, setBusy] = useState(false)
  const act = (t: 'call.answer' | 'call.decline') => {
    setBusy(true)
    void request(t, {}).finally(() => setBusy(false))
  }
  const who = call?.name || call?.number || 'Unknown number'
  const number = call?.number
  return (
    <div className="p-2">
      <motion.div
        initial={{ opacity: 0, y: -10, scale: 0.98 }}
        animate={{ opacity: 1, y: 0, scale: 1 }}
        transition={spring}
        className="drag flex h-[108px] items-center gap-3 rounded-[24px] bg-bg px-5 shadow-[0_10px_30px_rgba(0,0,0,0.35),0_0_0_1px_var(--surface-strong)]"
      >
        <div className="min-w-0 flex-1">
          <div className="no-drag text-[12.5px] text-ink/50">
            Ringing
            {number ? (
              <>
                {' · '}
                <button onClick={() => void calm.invoke('textBack', number, call?.name || undefined)} className="text-ink/85 hover:text-ink">
                  Text back
                </button>
              </>
            ) : null}
          </div>
          <div className="truncate text-[18px]">{who}</div>
          {call?.name && call.number ? <div className="truncate text-[12.5px] text-ink/45">{call.number}</div> : null}
        </div>
        <div className="no-drag flex gap-2">
          <button disabled={busy} onClick={() => act('call.decline')} className="h-10 rounded-full bg-surface px-4 text-[14px] hover:bg-surface-strong disabled:opacity-40">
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
