import { ArrowUp02Icon, PencilEdit02Icon, Search01Icon } from '@hugeicons/core-free-icons'
import { AnimatePresence, motion } from 'motion/react'
import { useEffect, useLayoutEffect, useRef, useState } from 'react'
import type { SmsThread } from '../../shared/protocol'
import { clock, request, RequestError, useContactSearch, useRequest, useSnapshot } from '../lib/calm'
import { threadMarks } from '../lib/format'
import { ScrollEdge } from '../ui/ChatParts'
import { AwayNote, Empty, Group, PillField, RoundButton, Rise, Row, Skeleton, softSpring, useToast } from '../ui/kit'

/** [compose]: opened by Text back, so the number is set and the text field takes focus. */
type Open = { threadId: string | null; address: string; name?: string; compose?: boolean }

/** A number Text back wants open. Messages takes it once its threads load, mounted already or not. */
let textTo: { address: string; name?: string } | null = null
const wanting = new Set<() => void>()
export function textBack(address: string, name?: string) {
  textTo = { address, name }
  wanting.forEach((wake) => wake())
}

/**
 * The phone takes a text at once but stores it a moment later, and says nothing
 * when it does. Ask again a few times after a send so the thread and the
 * conversation catch up.
 */
const FOLLOW_UPS_MS = [0, 1500, 4000, 10000]
const followUp = (reload: () => void) => FOLLOW_UPS_MS.forEach((ms) => setTimeout(reload, ms))

/** Phones format the same number many ways (+91 98000 00011, 9800000011), so compare the last 10 digits. */
const sameNumber = (a: string, b: string) => a.replace(/\D/g, '').slice(-10) === b.replace(/\D/g, '').slice(-10)

export function Messages() {
  const phone = useSnapshot().phone
  const [threads, reload] = useRequest('sms.threads', { limit: 60 })
  const [open, setOpen] = useState<Open | null>(null)
  const [query, setQuery] = useState('')
  // The first text to a new number creates its thread on the phone; open it once the list has it.
  const [sentTo, setSentTo] = useState<string | null>(null)
  useEffect(() => {
    if (!sentTo || threads.state !== 'ready') return
    const thread = threads.data.threads.find((t) => sameNumber(t.address, sentTo))
    if (!thread) return
    setOpen(thread)
    setSentTo(null)
  }, [threads, sentTo])
  const [wanted, setWanted] = useState(textTo)
  useEffect(() => {
    const wake = () => setWanted(textTo)
    wanting.add(wake)
    return () => {
      wanting.delete(wake)
    }
  }, [])
  useEffect(() => {
    if (!wanted || threads.state !== 'ready') return
    const thread = threads.data.threads.find((t) => sameNumber(t.address, wanted.address))
    setOpen({ ...(thread ?? { threadId: null, ...wanted }), compose: true })
    textTo = null
    setWanted(null)
  }, [threads, wanted])

  const away = !phone?.connected
  // Away, the last copy of the texts still shows, read only.
  if (away && threads.state !== 'ready') return <Shell><AwayNote /></Shell>
  if (threads.state === 'error' && threads.code === 'unsupported') {
    return (
      <Shell>
        <Empty
          title="Texts need the CalmOS Link app"
          body="Android only lets a texting app read and send SMS. Install CalmOS Link on the phone, then come back here."
        />
      </Shell>
    )
  }
  if (threads.state === 'error') return <Shell><Empty title="Could not load texts" body={threads.message} /></Shell>

  const list = threads.state === 'ready' ? threads.data.threads : []
  const q = query.trim().toLowerCase()
  const shown = q ? list.filter((t) => `${t.name ?? ''} ${t.address} ${t.snippet}`.toLowerCase().includes(q)) : list
  // A picked contact opens their existing conversation when there is one.
  const pick = (name: string, number: string) => setOpen(list.find((t) => sameNumber(t.address, number)) ?? { threadId: null, address: number, name })
  const sent = (address: string) => {
    followUp(reload)
    if (!open?.threadId) setSentTo(address)
  }

  return (
    <div className="flex h-full gap-0 px-4 pb-24">
      <aside className={`flex min-h-0 w-full flex-col md:w-[300px] md:shrink-0 ${open ? 'hidden md:flex' : ''}`}>
        <div className="flex items-end justify-between px-2 pb-3 pt-1">
          <h1 className="display text-[30px] leading-tight">Messages</h1>
          <RoundButton icon={PencilEdit02Icon} label="New text" size={36} onClick={() => setOpen({ threadId: null, address: '' })} />
        </div>
        {away ? (
          <div className="px-2">
            <AwayNote />
          </div>
        ) : null}
        <div className="px-1 pb-2">
          <PillField icon={Search01Icon} value={query} onChange={setQuery} placeholder="Search" />
        </div>
        <div className="scroll min-h-0 flex-1 px-1">
          {threads.state === 'loading' ? (
            <Skeleton count={8} />
          ) : !shown.length ? (
            <Empty title={q ? 'No matches' : 'No texts yet'} />
          ) : (
            shown.map((thread, index) => (
              <Rise key={thread.threadId} index={index}>
                <ThreadRow thread={thread} active={open?.threadId === thread.threadId} onClick={() => setOpen(thread)} />
              </Rise>
            ))
          )}
        </div>
      </aside>
      <section className={`min-h-0 min-w-0 flex-1 md:pl-4 ${open ? 'flex' : 'hidden md:flex'} flex-col`}>
        {open ? (
          <Conversation key={open.threadId ?? `new:${open.address}`} open={open} onBack={() => setOpen(null)} onSent={sent} onPick={pick} />
        ) : (
          <div className="grid flex-1 place-items-center text-[14px] text-ink/40">Pick a conversation</div>
        )}
      </section>
    </div>
  )
}

function Shell({ children }: { children: React.ReactNode }) {
  return (
    <div className="scroll h-full px-6 pb-32 pt-2">
      <div className="mx-auto max-w-2xl">
        <h1 className="display pb-3 pt-1 text-[30px] leading-tight">Messages</h1>
        {children}
      </div>
    </div>
  )
}

function ThreadRow({ thread, active, onClick }: { thread: SmsThread; active: boolean; onClick: () => void }) {
  return (
    <button
      onClick={onClick}
      className={`flex w-full items-start gap-3 rounded-[16px] px-3 py-2.5 text-left transition-colors ${active ? 'bg-surface-strong liquid:glass-rim' : 'hover:bg-ink/[0.05]'}`}
    >
      <div className="min-w-0 flex-1">
        <div className="flex items-baseline gap-2">
          <span className={`truncate text-[14.5px] ${thread.unread ? 'font-semibold' : ''}`}>{thread.name || thread.address}</span>
          <span className="ml-auto shrink-0 text-[12px] text-ink/40">{clock(thread.time)}</span>
        </div>
        <div className={`truncate text-[13px] ${thread.unread ? 'text-ink/80' : 'text-ink/45'}`}>{thread.snippet}</div>
      </div>
    </button>
  )
}

function Conversation({
  open,
  onBack,
  onSent,
  onPick,
}: {
  open: Open
  onBack: () => void
  onSent: (address: string) => void
  onPick: (name: string, number: string) => void
}) {
  const toast = useToast()
  const [address, setAddress] = useState(open.address)
  const [text, setText] = useState('')
  const [sending, setSending] = useState(false)
  // Sent texts the phone has not stored yet, shown faded until it has.
  const [outbox, setOutbox] = useState<{ id: string; body: string; time: number }[]>([])
  const [messages, reload] = useRequest('sms.messages', open.threadId ? { threadId: open.threadId, limit: 80 } : null)
  const end = useRef<HTMLDivElement>(null)
  const choosing = !open.threadId && !open.name && !open.compose
  const { contacts, denied } = useContactSearch(address, choosing)
  const stored = messages.state === 'ready' ? [...messages.data.messages].sort((a, b) => a.time - b.time) : []
  const waiting = outbox.filter((o) => !stored.some((m) => m.out && m.body === o.body && m.time >= o.time - 60_000))
  const list = [...stored.map((m) => ({ ...m, pending: false })), ...waiting.map((o) => ({ ...o, out: true, pending: true }))]
  const marks = threadMarks(list)

  useLayoutEffect(() => {
    end.current?.scrollIntoView({ block: 'end' })
  }, [list.length])

  const send = async () => {
    const body = text.trim()
    const to = address.trim()
    if (!body || !to) return
    setSending(true)
    try {
      await request('sms.send', { address: to, body })
      setText('')
      setOutbox((o) => [...o, { id: crypto.randomUUID(), body, time: Date.now() }])
      followUp(reload)
      onSent(to)
    } catch (error) {
      toast(
        error instanceof RequestError && error.code === 'unsupported'
          ? 'Sending texts needs the CalmOS Link app on the phone'
          : error instanceof RequestError
            ? error.message
            : 'The phone did not respond',
      )
    } finally {
      setSending(false)
    }
  }

  return (
    <div className="flex min-h-0 flex-1 flex-col">
      <div className="flex items-center gap-2 px-1 pb-3 pt-2">
        <button onClick={onBack} className="rounded-full px-2 py-1 text-[13px] text-ink/60 hover:text-ink md:hidden">
          Back
        </button>
        {!choosing ? (
          <div className="min-w-0">
            <div className="truncate text-[17px]">{open.name || open.address}</div>
            {open.name ? <div className="truncate text-[12.5px] text-ink/45">{open.address}</div> : null}
          </div>
        ) : (
          <input
            autoFocus
            value={address}
            onChange={(e) => setAddress(e.target.value)}
            placeholder="Name or phone number"
            className="selectable h-10 min-w-0 flex-1 rounded-full bg-surface px-4 text-[14.5px] outline-none focus:bg-surface-strong liquid:glass liquid:focus:bg-surface-strong"
          />
        )}
      </div>
      {/* In Liquid glass the texts sit on the window and fade out softly under the header. */}
      <div className="scroll min-h-0 flex-1 rounded-[20px] bg-ink/[0.04] px-3 py-3 liquid:rounded-none liquid:bg-transparent liquid:[mask-image:linear-gradient(to_bottom,transparent,#000_20px)]">
        {messages.state === 'error' ? <Empty title="Could not load this conversation" body={messages.message} /> : null}
        {open.threadId && messages.state === 'loading' && !waiting.length ? <Skeleton count={5} /> : null}
        {choosing && denied ? <Empty title="Contacts are not shared" body="Allow contacts for CalmOS on the phone to search them here." /> : null}
        {choosing && contacts?.length ? (
          <Group>
            {contacts.flatMap((contact) =>
              contact.numbers.map((number) => (
                <Row key={`${contact.name}-${number}`} title={contact.name} sub={number} onClick={() => onPick(contact.name, number)} />
              )),
            )}
          </Group>
        ) : null}
        <AnimatePresence initial={false}>
          {list.map((m, i) => (
            <motion.div
              key={m.id}
              layout="position"
              initial={{ opacity: 0, y: 8 }}
              animate={{ opacity: 1, y: 0 }}
              transition={softSpring}
            >
              {marks[i].day ? <div className="pb-2 pt-3 text-center text-[12.5px] text-ink/45">{marks[i].day}</div> : null}
              <div className={`flex py-[3px] ${m.out ? 'justify-end' : 'justify-start'}`}>
                <div
                  className={`selectable max-w-[78%] whitespace-pre-wrap break-words rounded-[18px] px-3.5 py-2 text-[14px] leading-snug ${m.out ? 'bg-ink text-bg' : 'bg-surface-strong liquid:glass-rim'} ${m.pending ? 'opacity-50' : ''}`}
                >
                  {m.body}
                </div>
              </div>
              {m.pending ? (
                <div className="px-2 pb-2 text-right text-[12px] text-ink/40">Sending</div>
              ) : marks[i].time ? (
                <div className={`px-2 pb-2 text-[12px] text-ink/40 ${m.out ? 'text-right' : ''}`}>{marks[i].time}</div>
              ) : null}
            </motion.div>
          ))}
        </AnimatePresence>
        <div ref={end} className="liquid:h-[88px]" />
      </div>
      {/*
       * In Liquid glass the field floats over the end of the conversation, which
       * blurs out under it. The margin pulls it up by exactly its own height
       * (pt-7 + the 48 px field), and the spacer under the last text makes room.
       */}
      <div className="pt-3 liquid:relative liquid:-mt-[76px] liquid:pt-7">
        <ScrollEdge />
        <div className="liquid:relative">
          <PillField
            value={text}
            onChange={setText}
            onSubmit={() => void send()}
            disabled={sending}
            autoFocus={open.compose}
            placeholder="Text message"
            trailing={<RoundButton icon={ArrowUp02Icon} label="Send" size={38} active={!!text.trim()} disabled={sending} onClick={() => void send()} />}
          />
        </div>
      </div>
    </div>
  )
}
