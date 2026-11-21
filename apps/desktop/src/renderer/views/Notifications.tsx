import { ArrowUp02Icon, Cancel01Icon } from '@hugeicons/core-free-icons'
import { AnimatePresence } from 'motion/react'
import { useState } from 'react'
import type { Notif } from '../../shared/protocol'
import { calm, clock, request, RequestError, useNow, useSnapshot } from '../lib/calm'
import { ACTION_TOAST_MS, AwayNote, Empty, Page, PhoneImage, Pill, PillField, RoundButton, Rise, useToast } from '../ui/kit'

/**
 * Dismissals wait out the Undo toast before reaching the phone. Kept outside
 * the view so leaving the page does not lose or cancel them.
 */
const pending = new Map<string, ReturnType<typeof setTimeout>>()

function useDismiss() {
  const toast = useToast()
  const [hidden, setHidden] = useState(() => new Set(pending.keys()))
  const show = (keys: string[]) => {
    for (const key of keys) {
      clearTimeout(pending.get(key))
      pending.delete(key)
    }
    setHidden(new Set(pending.keys()))
  }
  return {
    hidden,
    dismiss: (keys: string[], text: string) => {
      for (const key of keys) {
        pending.set(
          key,
          setTimeout(() => {
            pending.delete(key)
            void calm.invoke('event', 'notif.dismiss', { key })
          }, ACTION_TOAST_MS),
        )
      }
      setHidden(new Set(pending.keys()))
      toast(text, { label: 'Undo', run: () => show(keys) })
    },
  }
}

export function Notifications() {
  const phone = useSnapshot().phone
  useNow(30_000)
  const { hidden, dismiss } = useDismiss()
  const items = (phone?.notifications ?? []).filter((item) => !hidden.has(item.key))
  const clearAll = () => dismiss(items.map((item) => item.key), items.length === 1 ? `Dismissed ${items[0].appName}` : `Cleared ${items.length} notifications`)
  return (
    <Page title="Notifications" trailing={phone?.connected && items.length ? <Pill onClick={clearAll}>Clear all</Pill> : null}>
      <AwayNote />
      {!items.length ? (
        <Empty title="Nothing waiting" />
      ) : (
        <div className="flex flex-col gap-2.5 pt-2">
          <AnimatePresence initial={false}>
            {items.map((item, index) => (
              <Rise key={item.key} index={index}>
                <Item item={item} away={!phone?.connected} onDismiss={() => dismiss([item.key], `Dismissed ${item.appName}`)} />
              </Rise>
            ))}
          </AnimatePresence>
        </div>
      )}
    </Page>
  )
}

function Item({ item, away, onDismiss }: { item: Notif; away: boolean; onDismiss: () => void }) {
  const toast = useToast()
  const [replying, setReplying] = useState(false)
  const [text, setText] = useState('')
  const [sending, setSending] = useState(false)
  const fail = (error: unknown) => toast(error instanceof RequestError ? `The phone said: ${error.message}` : 'The phone did not respond')

  const reply = async () => {
    if (!text.trim()) return
    setSending(true)
    try {
      await request('notif.reply', { key: item.key, text: text.trim() })
      setText('')
      setReplying(false)
      toast('Sent')
    } catch (error) {
      fail(error)
    } finally {
      setSending(false)
    }
  }

  const lines = item.messages?.length ? item.messages.slice(-3) : null
  return (
    <div className={`group rounded-[20px] bg-ink/[0.07] px-[18px] py-3.5 liquid:rounded-[22px] liquid:glass ${away ? 'opacity-55' : ''}`}>
      <div className="flex items-start gap-3">
        <PhoneImage kind="icon" id={item.pkg} className="mt-0.5 h-7 w-7 shrink-0 rounded-lg" />
        <div className="min-w-0 flex-1">
          <div className="flex items-baseline gap-2 text-[12.5px] text-ink/45">
            <span className="truncate">{item.appName}</span>
            <span className="shrink-0">{clock(item.time)}</span>
          </div>
          <div className="selectable truncate text-[15px]">{item.title}</div>
          {lines ? (
            <div className="selectable mt-0.5 space-y-0.5 text-[13.5px] text-ink/70">
              {lines.map((line, i) => (
                <div key={i} className="line-clamp-2">
                  <span className="text-ink/45">{line.sender}: </span>
                  {line.text}
                </div>
              ))}
            </div>
          ) : item.text ? (
            <div className="selectable mt-0.5 line-clamp-3 text-[13.5px] text-ink/70">{item.text}</div>
          ) : null}
        </div>
        {away ? null : <RoundButton icon={Cancel01Icon} label="Dismiss" size={30} onClick={onDismiss} />}
      </div>
      {!away && (item.canReply || item.actions.length) ? (
        <div className="mt-3 flex flex-wrap gap-2 pl-10">
          {item.canReply && !replying ? <Pill onClick={() => setReplying(true)}>Reply</Pill> : null}
          {item.actions.map((action) => (
            <Pill key={action.id} onClick={() => void request('notif.action', { key: item.key, actionId: action.id }).catch(fail)}>
              {action.title}
            </Pill>
          ))}
        </div>
      ) : null}
      {replying ? (
        <div className="mt-3 pl-10">
          <PillField
            value={text}
            onChange={setText}
            onSubmit={() => void reply()}
            autoFocus
            disabled={sending}
            placeholder={`Reply to ${item.title}`}
            trailing={<RoundButton icon={ArrowUp02Icon} label="Send" size={38} active={!!text.trim()} disabled={sending} onClick={() => void reply()} />}
          />
        </div>
      ) : null}
    </div>
  )
}
