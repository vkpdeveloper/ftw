import { ArrowUp02Icon, Cancel01Icon } from '@hugeicons/core-free-icons'
import { AnimatePresence } from 'motion/react'
import { useState } from 'react'
import type { Notif } from '../../shared/protocol'
import { calm, clock, request, RequestError, useAppIcon, useNow, useSnapshot } from '../lib/calm'
import { Empty, Page, Pill, PillField, RoundButton, Rise, useToast } from '../ui/kit'

export function Notifications() {
  const phone = useSnapshot().phone
  useNow(30_000)
  const items = phone?.notifications ?? []
  return (
    <Page title="Notifications">
      {!phone?.connected ? (
        <Empty title="Your phone is away" body="New notifications show here when it is back." />
      ) : !items.length ? (
        <Empty title="Nothing waiting" />
      ) : (
        <div className="flex flex-col gap-2.5 pt-2">
          <AnimatePresence initial={false}>
            {items.map((item, index) => (
              <Rise key={item.key} index={index}>
                <Item item={item} />
              </Rise>
            ))}
          </AnimatePresence>
        </div>
      )}
    </Page>
  )
}

function Item({ item }: { item: Notif }) {
  const icon = useAppIcon(item.pkg)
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
    <div className="group rounded-[20px] bg-ink/[0.07] px-[18px] py-3.5">
      <div className="flex items-start gap-3">
        {icon ? <img src={icon} className="mt-0.5 h-7 w-7 shrink-0 rounded-lg" alt="" /> : <div className="mt-0.5 h-7 w-7 shrink-0 rounded-lg bg-surface" />}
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
        <RoundButton icon={Cancel01Icon} label="Dismiss" size={30} onClick={() => void calm.invoke('event', 'notif.dismiss', { key: item.key })} />
      </div>
      {item.canReply || item.actions.length ? (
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
