import { useMemo } from 'react'
import { heldText, type Held, type HeldSend } from '../../shared/outbox'
import { calm, RequestError, useSnapshotPart } from '../lib/calm'
import { Pill } from './kit'

/** Replies held for the focused phone that [match] picks; stable while they stay the same. */
export function useHeld(match: (held: Held) => boolean): Held[] {
  const key = useSnapshotPart((s) => JSON.stringify(s.held.filter(match)))
  return useMemo(() => JSON.parse(key) as Held[], [key])
}

/**
 * Sends a reply or a text now, or holds it until the phone is back when it is
 * away (shared/outbox.ts). Resolves true when it was held; throws
 * RequestError when the phone said no.
 */
export async function replySend(send: HeldSend): Promise<boolean> {
  const outcome = await calm.invoke('replySend', send)
  if (!outcome.ok) throw new RequestError(outcome.code, outcome.msg)
  return outcome.held
}

/** A held reply: its words, Send as Waits for the phone, and a way to let it go. */
export function HeldReply({ held }: { held: Held }) {
  const phone = useSnapshotPart((s) => s.phone?.name || 'the phone')
  return (
    <div className="flex items-center gap-2">
      <div className="selectable min-w-0 flex-1 truncate text-[13.5px] text-ink/80">{heldText(held)}</div>
      <Pill disabled title={`Sends when ${phone} is back`}>
        Waits for {phone}
      </Pill>
      <Pill onClick={() => void calm.invoke('heldDrop', held.id)}>Don't send</Pill>
    </div>
  )
}
