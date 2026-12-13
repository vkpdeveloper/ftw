import { motion } from 'motion/react'
import { useEffect, useState } from 'react'
import { canTextBack } from '../../shared/buildshares'
import { incomingCallLabel } from '../../shared/home'
import { callErrorWords } from '../../shared/phoneerrors'
import { useUnshared } from '../lib/buildshares'
import { calm, request, RequestError, useSnapshotPart } from '../lib/calm'
import { useLiquid } from '../lib/look'
import { spring } from '../ui/kit'

/** Small always-on-top card for a ringing phone. Main hides the window when the call stops ringing. */
export function CallPopup() {
  const call = useSnapshotPart((s) => s.phone?.call)
  const phone = useSnapshotPart((s) => s.phone?.name || 'The phone')
  // Mac and Windows can't take the call's sound: it is answered on the phone. Linux may, once call audio is set up.
  const onPhone = useSnapshotPart((s) => s.os !== 'linux')
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)
  // In Liquid glass the window is the card on native glass, which cannot slide with the page.
  const liquid = useLiquid()
  // A new ring starts clean.
  const ringId = `${call?.number ?? ''}|${call?.name ?? ''}`
  useEffect(() => setError(null), [ringId])
  const act = (t: 'call.answer' | 'call.decline') => {
    setBusy(true)
    setError(null)
    void request(t, {})
      .catch((e: unknown) => setError(e instanceof RequestError ? callErrorWords(t, e.code, e.message, phone) : `Couldn't ${t === 'call.answer' ? 'answer' : 'decline'}. The phone did not respond.`))
      .finally(() => setBusy(false))
  }
  const who = call?.name || call?.number || 'Unknown number'
  // A phone whose build can't share texts gets no Text back.
  const textTo = canTextBack(useUnshared()) ? call?.number : undefined
  return (
    <div className="p-2 liquid:p-0">
      <motion.div
        // Read out as it opens: "Incoming call from Sam", with Decline and Answer inside.
        role="alertdialog"
        aria-label={incomingCallLabel(call?.name, call?.number)}
        initial={liquid ? false : { opacity: 0, y: -10, scale: 0.98 }}
        animate={{ opacity: 1, y: 0, scale: 1 }}
        transition={spring}
        className={`drag flex flex-col justify-center gap-1.5 rounded-[24px] bg-bg px-5 shadow-[0_10px_30px_rgba(0,0,0,0.35),0_0_0_1px_var(--surface-strong)] liquid:bg-[var(--page)] liquid:glass-rim ${onPhone || error ? 'h-[128px]' : 'h-[108px]'}`}
      >
        <div className="flex items-center gap-3">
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
            {call?.name && call.number ? <div className="truncate text-[12.5px] text-muted">{call.number}</div> : null}
          </div>
          <div className="no-drag flex gap-2">
            <button disabled={busy} onClick={() => act('call.decline')} className="h-10 rounded-full bg-surface px-4 text-[14px] hover:bg-surface-strong disabled:opacity-40 liquid:glass liquid:hover:bg-surface-strong">
              Decline
            </button>
            <button disabled={busy} onClick={() => act('call.answer')} className="h-10 rounded-full bg-ink px-4 text-[14px] font-medium text-bg hover:opacity-90 disabled:opacity-40">
              Answer
            </button>
          </div>
        </div>
        {error ? (
          <div role="alert" className="no-drag line-clamp-2 text-[12.5px] leading-snug text-ink/80">
            {error}
          </div>
        ) : onPhone ? (
          <div className="truncate text-[12.5px] text-ink/50">Answers on the phone</div>
        ) : null}
      </motion.div>
    </div>
  )
}
