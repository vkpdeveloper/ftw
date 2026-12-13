import { ArrowLeft01Icon, PencilEdit02Icon } from '@hugeicons/core-free-icons'
import { motion } from 'motion/react'
import { memo, useEffect, useLayoutEffect, useRef, useState } from 'react'
import type { ChatMessage } from '../../shared/protocol'
import { cache, calm, clock, RequestError, useHasFeature, useRequest, useSnapshotPart } from '../lib/calm'
import { chatOpened, chatToOpen } from '../lib/nav'
import { useAssistantStream, type LiveItem } from '../lib/stream'
import { chatRows, Composer, draftAttachment, flyUp, MessageAttachments, primeThumb, riseIn, toDrafts, WorkBlock, type ChatRow, type Draft } from '../ui/ChatParts'
import { AwayNote, Empty, Icon, Pill, RoundButton, Rise, ScrollEdge, Skeleton } from '../ui/kit'
import { Markdown } from '../ui/Markdown'

/** Which conversation is open. [key] stays put when a new chat gets its id, so it does not reload. */
type Open = { key: string; chatId: string | null }

const newChat = (): Open => ({ key: `new-${Date.now()}`, chatId: null })
const wide = () => window.matchMedia('(min-width: 768px)').matches

export function Chats() {
  const connected = useSnapshotPart((s) => !!s.phone?.connected)
  const has = useHasFeature('chats')
  const away = !connected
  // Away, the last copy of the chats still shows, read only.
  const [chats, reloadChats] = useRequest('chats.list', has || away ? {} : null)
  // Wide windows open on a new chat like the desktop chat apps; narrow ones start on the list.
  // The bar's Continue in Assistant opens a chat first (lib/nav.ts).
  const [open, setOpen] = useState<Open | null>(() => {
    const target = chatToOpen()
    if (target) return target.chatId ? { key: target.chatId, chatId: target.chatId } : newChat()
    return wide() ? newChat() : null
  })
  useEffect(chatOpened, [])

  if ((away && chats.state !== 'ready') || (!away && !has)) {
    return (
      <div className="scroll h-full px-6 pt-2">
        <div className="mx-auto max-w-2xl">
          <h1 className="display pb-3 pt-1 text-[30px] leading-tight">Assistant</h1>
          {away ? (
            <AwayNote />
          ) : (
            <Empty
              title="Assistant is off on the phone"
              body="To chat here, set AI to On in CalmOS on the phone, under Settings > AI. Then in Settings > Computers, tap this computer and check that Assistant and chats is on."
            />
          )}
        </div>
      </div>
    )
  }
  const list = chats.state === 'ready' ? [...chats.data.chats].sort((a, b) => b.updated - a.updated) : []
  const bot = (chats.state === 'ready' && chats.data.bot) || 'your phone'
  return (
    <div className="flex h-full pb-24">
      <aside className={`flex min-h-0 w-full flex-col px-3 md:w-[260px] md:shrink-0 ${open ? 'hidden md:flex' : ''}`}>
        <div className="flex items-end justify-between px-2 pb-3 pt-1">
          <h1 className="display text-[30px] leading-tight">Assistant</h1>
          <RoundButton icon={PencilEdit02Icon} label="New chat" size={36} onClick={() => setOpen(newChat())} />
        </div>
        {away ? (
          <div className="px-2">
            <AwayNote />
          </div>
        ) : null}
        <div className="scroll min-h-0 flex-1">
          {chats.state === 'loading' ? <Skeleton count={7} /> : null}
          {chats.state === 'error' ? <Empty title="Could not load chats" body={chats.message} /> : null}
          {chats.state === 'ready' && !list.length ? <div className="px-3 py-2 text-[14px] text-ink/45">No chats yet</div> : null}
          {list.map((chat, index) => (
            <Rise key={chat.id} index={index}>
              <button
                onClick={() => setOpen({ key: chat.id, chatId: chat.id })}
                className={`flex w-full items-baseline gap-2 rounded-[14px] px-3 py-2.5 text-left transition-colors ${open?.chatId === chat.id ? 'bg-surface-strong liquid:glass-rim' : 'hover:bg-ink/[0.05]'}`}
              >
                <span className="min-w-0 flex-1 truncate text-[14.5px]">{chat.title || 'Untitled chat'}</span>
                <span className="shrink-0 text-[12px] text-ink/40">{clock(chat.updated)}</span>
              </button>
            </Rise>
          ))}
        </div>
      </aside>
      <section className={`min-h-0 min-w-0 flex-1 flex-col ${open ? 'flex' : 'hidden md:flex'}`}>
        {open ? (
          <Conversation
            key={open.key}
            chatId={open.chatId}
            bot={bot}
            onBack={() => setOpen(null)}
            onSaved={(chatId) => {
              reloadChats()
              if (open.chatId !== chatId) setOpen({ key: open.key, chatId })
            }}
          />
        ) : null}
      </section>
    </div>
  )
}

/** The turn being answered: the sent message, its files and the chat as it was before it. */
interface Pending {
  message: Extract<ChatMessage, { role: 'user' }>
  drafts: Draft[]
  // Held while the turn runs, so a refresh that already holds part of the turn cannot show it twice.
  before: ChatMessage[]
}

function liveMessages(items: LiveItem[]): ChatMessage[] {
  const now = Date.now()
  return items.map((item) =>
    item.kind === 'text' ? { role: 'assistant', text: item.text, time: now } : { role: 'step', time: now, ...item.step },
  )
}

function Conversation({ chatId, bot, onBack, onSaved }: { chatId: string | null; bot: string; onBack: () => void; onSaved: (chatId: string) => void }) {
  const phoneId = useSnapshotPart((s) => s.phone?.id)
  const [history] = useRequest('chats.get', chatId ? { chatId } : null)
  const [pending, setPending] = useState<Pending | null>(null)
  const [text, setText] = useState('')
  const [drafts, setDrafts] = useState<Draft[]>([])
  const [problem, setProblem] = useState<string | null>(null)
  const [dragging, setDragging] = useState(false)
  const stream = useAssistantStream()
  const scroller = useRef<HTMLDivElement>(null)
  const seen = useRef<Set<string> | null>(null)

  const saved = pending?.before ?? (history.state === 'ready' ? history.data.messages : [])
  const messages = pending ? [...saved, pending.message, ...liveMessages(stream.items)] : saved
  const rows = chatRows(messages, pending ? saved.length + 1 : null, stream.busy)
  // Rows already there when the chat opened do not animate in.
  if (seen.current === null && (history.state === 'ready' || !chatId)) seen.current = new Set(rows.map((r) => r.key))

  useLayoutEffect(() => {
    const el = scroller.current
    if (el) el.scrollTop = el.scrollHeight
  }, [rows.length, stream.text.length, stream.error, history.state])

  const send = async (turn?: Pending) => {
    const value = turn?.message.text ?? text.trim()
    const files = turn?.drafts ?? drafts
    if ((!value && !files.length) || stream.busy) return
    const next: Pending = turn ?? { message: { role: 'user', text: value, time: Date.now() }, drafts: files, before: saved }
    setPending(next)
    setText('')
    setDrafts([])
    setProblem(null)
    const result = await stream.run(async (tag) => {
      const outcome = await calm.invoke('chatSend', { chatId: chatId ?? undefined, text: value, paths: files.map((f) => f.path) }, tag)
      if (!outcome.ok) throw new RequestError(outcome.code, outcome.msg)
      return outcome.data
    })
    if (!result) return
    const turnMessages = result.messages ?? [next.message, { role: 'assistant', text: result.text ?? '', time: Date.now() }]
    // The sent photos already show from this computer; keep those instead of fetching them back.
    const sentPhotos = turnMessages[0]?.role === 'user' ? (turnMessages[0].attachments ?? []).filter((a) => a.kind === 'image') : []
    const previews = files.filter((f) => f.preview)
    sentPhotos.forEach((photo, i) => previews[i]?.preview && primeThumb(photo.id, previews[i].preview!))
    // The finished turn goes straight into the cached chat, under its id, so a new chat keeps what it shows.
    if (phoneId) cache.write(phoneId, 'chats.get', { chatId: result.chatId }, () => ({ messages: [...next.before, ...turnMessages] }))
    setPending(null)
    stream.reset()
    onSaved(result.chatId)
  }

  const empty = !messages.length && (history.state === 'ready' || !chatId)
  const composer = (
    <Composer
      value={text}
      onChange={setText}
      drafts={drafts}
      onDrafts={setDrafts}
      onProblem={setProblem}
      onSend={() => void send()}
      placeholder={`Message ${bot}`}
      busy={stream.busy}
      autoFocus
    />
  )

  return (
    <div
      className="relative flex min-h-0 flex-1 flex-col"
      onDragOver={(e) => {
        if (![...e.dataTransfer.types].includes('Files')) return
        e.preventDefault()
        setDragging(true)
      }}
      onDragLeave={(e) => {
        if (e.currentTarget === e.target) setDragging(false)
      }}
      onDrop={(e) => {
        e.preventDefault()
        setDragging(false)
        const { drafts: next, problem: why } = toDrafts([...e.dataTransfer.files], drafts)
        setDrafts(next)
        setProblem(why)
      }}
    >
      <div className="flex items-center px-3 pb-1 pt-1 md:hidden">
        <button onClick={onBack} className="flex items-center gap-1 rounded-full px-2 py-1 text-[13.5px] text-ink/60 hover:text-ink">
          <Icon icon={ArrowLeft01Icon} size={16} />
          Assistant
        </button>
      </div>
      {empty ? (
        <div className="flex flex-1 flex-col justify-center px-6">
          <div className="mx-auto w-full max-w-[48rem]">
            <motion.h2 {...riseIn} className="display pb-6 text-center text-[30px] leading-tight">
              What's on your mind?
            </motion.h2>
            {problem ? <div className="px-2 pb-2 text-[13.5px] text-ink/55">{problem}</div> : null}
            {composer}
          </div>
        </div>
      ) : (
        <>
          <div ref={scroller} className="scroll min-h-0 flex-1 px-6 liquid:[mask-image:linear-gradient(to_bottom,transparent,#000_40px)]">
            <div className="mx-auto flex w-full max-w-[48rem] flex-col pb-6 pt-12 liquid:pb-[108px]">
              {history.state === 'error' ? <Empty title="Could not load this chat" body={history.message} /> : null}
              {chatId && history.state === 'loading' && !pending ? <Skeleton count={4} /> : null}
              {rows.map((row) => (
                <RowView
                  key={row.key}
                  row={row}
                  animate={!seen.current?.has(row.key)}
                  drafts={pending && row.kind === 'message' && row.message === pending.message ? pending.drafts : undefined}
                />
              ))}
              {stream.error && pending ? (
                <motion.div {...riseIn} className="flex items-center gap-2.5 pl-1 pt-3">
                  <div className="min-w-0 flex-1 text-[15px] text-ink/80">{stream.error}</div>
                  <Pill onClick={() => void send(pending)}>Retry</Pill>
                </motion.div>
              ) : null}
            </div>
          </div>
          {/* In Liquid glass the composer floats over the end of the chat: pulled up by pt-8 + its 52 px. */}
          <div className="px-6 pt-2 liquid:relative liquid:-mt-[84px] liquid:pt-8">
            <ScrollEdge />
            <div className="mx-auto w-full max-w-[48rem] liquid:relative">
              {problem ? <div className="px-2 pb-2 text-[13.5px] text-ink/55">{problem}</div> : null}
              {composer}
            </div>
          </div>
        </>
      )}
      {dragging ? (
        <div className="pointer-events-none absolute inset-3 grid place-items-center rounded-[26px] border border-dashed border-ink/25 bg-bg/80 text-[15px] text-ink/70 liquid:glass-panel">
          Drop photos or files to send
        </div>
      ) : null}
    </div>
  )
}

type RowProps = { row: ChatRow; animate: boolean; drafts?: Draft[] }

// Rows are built again on every render; a message row with the same message and state draws the same.
const sameRow = (a: RowProps, b: RowProps) =>
  a.animate === b.animate &&
  a.drafts === b.drafts &&
  a.row.kind === 'message' &&
  b.row.kind === 'message' &&
  a.row.message === b.row.message &&
  a.row.streaming === b.row.streaming

/** One row of a chat; memoized so typing and streaming redraw only the rows that changed. */
const RowView = memo(function RowView({ row, animate, drafts }: RowProps) {
  if (row.kind === 'work') {
    return (
      <motion.div {...riseIn} initial={animate ? riseIn.initial : false} className="pt-3.5">
        <WorkBlock steps={row.steps} startedAt={row.startedAt} endedAt={row.endedAt} live={row.live} />
      </motion.div>
    )
  }
  const message = row.message
  if (message.role === 'user') {
    return (
      <motion.div {...flyUp} initial={animate ? flyUp.initial : false} className="flex flex-col items-end gap-1.5 pt-7 first:pt-0">
        {message.attachments?.length ? <MessageAttachments attachments={message.attachments} /> : null}
        {drafts?.length ? <MessageAttachments attachments={drafts.map(draftAttachment)} /> : null}
        {message.text ? (
          <div className="selectable max-w-[80%] whitespace-pre-wrap break-words rounded-[22px] bg-surface px-4 py-2.5 text-[15.5px] leading-[1.5] liquid:glass-rim">
            {message.text}
          </div>
        ) : null}
      </motion.div>
    )
  }
  return (
    <motion.div {...riseIn} initial={animate ? riseIn.initial : false} className="px-1 pt-3.5">
      <Markdown text={message.text} className="text-[15.5px] leading-[1.6]" streaming={row.streaming} />
      {message.sources?.length ? (
        <div className="flex flex-wrap gap-x-3 gap-y-1 pt-2 text-[12.5px]">
          {message.sources.map((url) => (
            <button key={url} onClick={() => void calm.invoke('openExternal', url)} className="max-w-[260px] truncate text-ink/45 hover:text-ink">
              {url.replace(/^https?:\/\/(www\.)?/, '').split('/')[0]}
            </button>
          ))}
        </div>
      ) : null}
    </motion.div>
  )
}, sameRow)
