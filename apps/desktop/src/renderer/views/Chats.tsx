import { ArrowUp02Icon, PencilEdit02Icon } from '@hugeicons/core-free-icons'
import { motion } from 'motion/react'
import { useLayoutEffect, useRef, useState } from 'react'
import type { ChatMessage } from '../../shared/protocol'
import { clock, request, useHasFeature, useRequest, useSnapshot } from '../lib/calm'
import { useAssistantStream } from '../lib/stream'
import { Empty, PillField, RoundButton, Rise, softSpring } from '../ui/kit'

const NEW = 'new'

export function Chats() {
  const phone = useSnapshot().phone
  const has = useHasFeature('chats')
  const [chats, reloadChats] = useRequest('chats.list', has ? {} : null)
  const [open, setOpen] = useState<string | null>(null)

  if (!phone?.connected || !has) {
    return (
      <div className="scroll h-full px-6 pt-2">
        <div className="mx-auto max-w-2xl">
          <h1 className="display pb-3 pt-1 text-[30px] leading-tight">Chats</h1>
          <Empty title={phone?.connected ? 'Chats are off on the phone' : 'Your phone is away'} />
        </div>
      </div>
    )
  }
  const list = chats.state === 'ready' ? [...chats.data.chats].sort((a, b) => b.updated - a.updated) : []
  return (
    <div className="flex h-full px-4 pb-24">
      <aside className={`flex min-h-0 w-full flex-col md:w-[280px] md:shrink-0 ${open ? 'hidden md:flex' : ''}`}>
        <div className="flex items-end justify-between px-2 pb-3 pt-1">
          <h1 className="display text-[30px] leading-tight">Chats</h1>
          <RoundButton icon={PencilEdit02Icon} label="New chat" size={36} onClick={() => setOpen(NEW)} />
        </div>
        <div className="scroll min-h-0 flex-1 px-1">
          {chats.state === 'error' ? <Empty title="Could not load chats" body={chats.message} /> : null}
          {chats.state === 'ready' && !list.length ? <Empty title="No chats yet" /> : null}
          {list.map((chat, index) => (
            <Rise key={chat.id} index={index}>
              <button
                onClick={() => setOpen(chat.id)}
                className={`flex w-full items-baseline gap-2 rounded-[16px] px-3 py-2.5 text-left transition-colors ${open === chat.id ? 'bg-surface-strong' : 'hover:bg-ink/[0.05]'}`}
              >
                <span className="min-w-0 flex-1 truncate text-[14.5px]">{chat.title || 'Untitled'}</span>
                <span className="shrink-0 text-[12px] text-ink/40">{clock(chat.updated)}</span>
              </button>
            </Rise>
          ))}
        </div>
      </aside>
      <section className={`min-h-0 min-w-0 flex-1 flex-col md:pl-4 ${open ? 'flex' : 'hidden md:flex'}`}>
        {open ? (
          <Conversation
            key={open}
            chatId={open === NEW ? null : open}
            onBack={() => setOpen(null)}
            onCreated={(id) => {
              reloadChats()
              setOpen(id)
            }}
          />
        ) : (
          <div className="grid flex-1 place-items-center text-[14px] text-ink/40">Pick a chat or start a new one</div>
        )}
      </section>
    </div>
  )
}

function Conversation({ chatId, onBack, onCreated }: { chatId: string | null; onBack: () => void; onCreated: (id: string) => void }) {
  const [history] = useRequest('chats.get', chatId ? { chatId } : null)
  const [sent, setSent] = useState<ChatMessage[]>([])
  const [text, setText] = useState('')
  const stream = useAssistantStream()
  const end = useRef<HTMLDivElement>(null)
  const messages = [...(history.state === 'ready' ? history.data.messages : []), ...sent]

  useLayoutEffect(() => {
    end.current?.scrollIntoView({ block: 'end' })
  }, [messages.length, stream.text])

  const send = async () => {
    const value = text.trim()
    if (!value || stream.busy) return
    setText('')
    setSent((s) => [...s, { role: 'user', text: value, time: Date.now() }])
    const result = await stream.run((tag) => request('chats.send', { chatId: chatId ?? undefined, text: value }, tag))
    if (!result) return
    const answer = result.text ?? ''
    if (!chatId) {
      onCreated(result.chatId)
      return
    }
    setSent((s) => [...s, { role: 'assistant', text: answer, time: Date.now() }])
    stream.reset()
  }

  return (
    <div className="flex min-h-0 flex-1 flex-col">
      <div className="flex items-center px-1 pb-3 pt-2 md:hidden">
        <button onClick={onBack} className="rounded-full px-2 py-1 text-[13px] text-ink/60 hover:text-ink">
          Back
        </button>
      </div>
      <div className="scroll min-h-0 flex-1 px-2 py-3 md:pt-[52px]">
        {!chatId && !messages.length ? <Empty title="Ask anything" body="It runs on your phone with its tools and sign-in." /> : null}
        {messages.map((m, i) => (
          <Bubble key={`${i}-${m.time}`} message={m} />
        ))}
        {stream.busy || stream.text ? <Bubble message={{ role: 'assistant', text: stream.text || '...', time: Date.now() }} /> : null}
        {stream.error ? <div className="px-1 py-2 text-[13.5px] text-ink/55">{stream.error}</div> : null}
        <div ref={end} />
      </div>
      <div className="pt-3">
        <PillField
          value={text}
          onChange={setText}
          onSubmit={() => void send()}
          autoFocus
          placeholder="Message"
          trailing={<RoundButton icon={ArrowUp02Icon} label="Send" size={38} active={!!text.trim()} disabled={stream.busy} onClick={() => void send()} />}
        />
      </div>
    </div>
  )
}

function Bubble({ message }: { message: ChatMessage }) {
  const mine = message.role === 'user'
  return (
    <motion.div initial={{ opacity: 0, y: 6 }} animate={{ opacity: 1, y: 0 }} transition={softSpring} className={`flex py-1.5 ${mine ? 'justify-end' : ''}`}>
      <div
        className={`selectable whitespace-pre-wrap break-words text-[14.5px] leading-relaxed ${mine ? 'max-w-[78%] rounded-[18px] bg-surface-strong px-3.5 py-2' : 'max-w-[92%] px-1'}`}
      >
        {message.text}
      </div>
    </motion.div>
  )
}
