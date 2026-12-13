import { ArrowUp02Icon, Cancel01Icon, File01Icon, Image01Icon, PencilEdit02Icon, Search01Icon } from '@hugeicons/core-free-icons'
import { AnimatePresence, motion } from 'motion/react'
import { memo, useEffect, useLayoutEffect, useMemo, useRef, useState } from 'react'
import type { MmsPart, SmsMessage, SmsThread } from '../../shared/protocol'
import { newestTime, showsNewest, type ShownTexts } from '../../shared/readstate'
import { calm, clock, request, RequestError, useContactSearch, useHasFeature, useImageUrl, usePush, useRequest, useSnapshotPart } from '../lib/calm'
import { threadMarks } from '../lib/format'
import { markThreadRead, THREADS, useThreads, useWindowActive } from '../lib/reads'
import { MAX_ATTACHMENTS, sameNumber, senderOf, splitAddresses, threadPeople, threadTitle } from '../lib/texts'
import { AwayNote, Empty, Group, Icon, PillField, RoundButton, Rise, Row, ScrollEdge, Skeleton, softSpring, useToast } from '../ui/kit'
import { failWords } from '../lib/fail'
import { replySend, useHeld } from '../ui/Held'
import { heldText } from '../../shared/outbox'

/**
 * [compose]: opened by Text back, so the number is set and the text field takes focus.
 * [addresses] and [names]: everyone in a group thread, from the phone's thread list.
 */
type Open = { threadId: string | null; address: string; name?: string; compose?: boolean; addresses?: string[]; names?: string[]; group?: boolean }

/**
 * A number Text back wants open, or with [threadId] that conversation (a group
 * thread has no one number). Messages takes it once its threads load, mounted
 * already or not.
 */
let textTo: { address: string; name?: string; threadId?: string } | null = null
const wanting = new Set<() => void>()
export function textBack(address: string, name?: string, threadId?: string) {
  textTo = { address, name, threadId }
  wanting.forEach((wake) => wake())
}

/**
 * The phone takes a text at once but stores it a moment later, and says nothing
 * when it does. Ask again a few times after a send so the thread and the
 * conversation catch up.
 */
const FOLLOW_UPS_MS = [0, 1500, 4000, 10000]
const followUp = (reload: () => void) => FOLLOW_UPS_MS.forEach((ms) => setTimeout(reload, ms))

export function Messages() {
  const connected = useSnapshotPart((s) => !!s.phone?.connected)
  const [threads, reload] = useThreads(THREADS)
  const phoneId = useSnapshotPart((s) => s.phone?.id ?? null)
  // The open conversation belongs to the phone it was opened on; another phone in focus shows none.
  const [opened, setOpened] = useState<{ open: Open; phoneId: string | null } | null>(null)
  const open = opened && opened.phoneId === phoneId ? opened.open : null
  const setOpen = (next: Open | null) => setOpened(next ? { open: next, phoneId } : null)
  // An open conversation that can be seen, once its texts have loaded, is read: here, and on the
  // phone when it lists readSync. A text that comes in while it shows, or a reply sent from here,
  // keeps it read once it is on screen: texts loaded before it (kept while a newer answer loads)
  // don't count for it. One the phone has not taken as read yet is asked again (see reads.ts).
  const canSync = useHasFeature('readSync')
  const active = useWindowActive()
  const [loaded, setLoaded] = useState<{ phoneId: string | null; shown: ShownTexts } | null>(null)
  const openThread =
    open?.threadId && threads.state === 'ready' ? threads.data.threads.find((t) => String(t.threadId) === String(open.threadId)) : undefined
  const seen = !!openThread && loaded?.phoneId === phoneId && showsNewest(openThread, loaded.shown)
  useEffect(() => {
    if (phoneId && active && openThread && seen) markThreadRead(phoneId, openThread, canSync)
  }, [phoneId, active, openThread, seen, canSync])
  const [query, setQuery] = useState('')
  // The first text to a new number creates its thread on the phone; open it once the list has it.
  const [sentTo, setSentTo] = useState<string[] | null>(null)
  useEffect(() => {
    if (!sentTo || threads.state !== 'ready') return
    const thread = threads.data.threads.find((t) => {
      const people = t.addresses?.length ? t.addresses : [t.address]
      return people.length === sentTo.length && sentTo.every((to) => people.some((p) => sameNumber(p, to)))
    })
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
    if (wanted.threadId) {
      // A conversation asked for by its thread: open it when the list has it, else the list stays.
      const thread = threads.data.threads.find((t) => t.threadId === wanted.threadId)
      if (thread) setOpen({ ...thread, compose: true })
    } else {
      const thread = threads.data.threads.find((t) => sameNumber(t.address, wanted.address))
      const { threadId: _threadId, ...to } = wanted
      setOpen({ ...(thread ?? { threadId: null, ...to }), compose: true })
    }
    textTo = null
    setWanted(null)
  }, [threads, wanted])

  const away = !connected
  // Away, the last copy of the texts still shows, read only.
  if (away && threads.state !== 'ready') return <Shell><AwayNote /></Shell>
  if (threads.state === 'error' && threads.code === 'unsupported') {
    return (
      <Shell>
        <Empty
          title="This phone does not share texts"
          body="This version of CalmOS on the phone leaves texts out. The full version shares them once you turn on Settings > Computers > Text messages."
        />
      </Shell>
    )
  }
  if (threads.state === 'error') return <Shell><Empty title="Could not load texts" body={threads.message} /></Shell>

  const list = threads.state === 'ready' ? threads.data.threads : []
  const q = query.trim().toLowerCase()
  const shown = q
    ? list.filter((t) => `${threadPeople(t).join(' ')} ${(t.addresses ?? [t.address]).join(' ')} ${t.snippet}`.toLowerCase().includes(q))
    : list
  // A picked contact opens their existing conversation when there is one.
  const pick = (name: string, number: string) =>
    setOpen(list.find((t) => !t.group && sameNumber(t.address, number)) ?? { threadId: null, address: number, name })
  const sent = (addresses: string[]) => {
    followUp(reload)
    if (!open?.threadId) setSentTo(addresses)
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
          <PillField icon={Search01Icon} value={query} onChange={setQuery} placeholder="Search" find />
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
          <Conversation
            key={open.threadId ?? `new:${open.address}`}
            open={open}
            onBack={() => setOpen(null)}
            onSent={sent}
            onPick={pick}
            onLoaded={(shown) => setLoaded(shown && { phoneId, shown })}
          />
        ) : (
          <div className="grid flex-1 place-items-center text-[14px] text-muted">Pick a conversation</div>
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
          <span className={`truncate text-[14.5px] ${thread.unread ? 'font-semibold' : ''}`}>{threadTitle(thread)}</span>
          <span className="ml-auto shrink-0 text-[12px] text-muted">{clock(thread.time)}</span>
        </div>
        <div className={`truncate text-[13px] ${thread.unread ? 'text-ink/80' : 'text-muted'}`}>{thread.snippet}</div>
      </div>
    </button>
  )
}

/** [held]: sent while the phone was away; it says it waits for the phone, and can be let go. */
type Outgoing = { id: string; body: string; time: number; pictures: number; held?: { label: string; drop: () => void } }

/** Stored texts, then sent ones the phone has not stored yet, then ones that wait for the phone. */
function bubbleList(stored: SmsMessage[], waiting: Outgoing[]) {
  return [
    ...stored.map((m) => ({ ...m, pending: false, held: undefined })),
    ...waiting.map((o) => ({ ...o, out: true, pending: true, address: '', name: undefined, parts: undefined, mms: false, waiting: false })),
  ]
}
type Bubble = ReturnType<typeof bubbleList>[number]

/** The texts of a conversation; memoized so typing in the field below does not redraw them. */
const Bubbles = memo(function Bubbles({ list, marks, group }: { list: Bubble[]; marks: ReturnType<typeof threadMarks>; group: boolean }) {
  return (
    <AnimatePresence initial={false}>
      {list.map((m, i) => (
        <motion.div
          key={m.id}
          layout="position"
          initial={{ opacity: 0, y: 8 }}
          animate={{ opacity: 1, y: 0 }}
          transition={softSpring}
        >
          {marks[i].day ? <div className="pb-2 pt-3 text-center text-[12.5px] text-muted">{marks[i].day}</div> : null}
          {group && !m.out && (marks[i].day || list[i - 1]?.out !== false || list[i - 1]?.address !== m.address) ? (
            <div className="px-3 pt-1 text-[12px] text-muted">{senderOf(m)}</div>
          ) : null}
          {m.parts?.length ? (
            <div className={`flex flex-col gap-1 py-[3px] ${m.out ? 'items-end' : 'items-start'}`}>
              {m.parts.map((part) => (
                <Attachment key={part.partId} part={part} />
              ))}
            </div>
          ) : null}
          {'pictures' in m && m.pictures ? (
            <div className="flex justify-end py-[3px] text-[13px] text-muted">
              {m.pictures === 1 ? '1 picture' : `${m.pictures} pictures`}
            </div>
          ) : null}
          {m.body || m.waiting ? (
            <div className={`flex py-[3px] ${m.out ? 'justify-end' : 'justify-start'}`}>
              <div
                className={`selectable max-w-[78%] whitespace-pre-wrap break-words rounded-[18px] px-3.5 py-2 text-[14px] leading-snug ${m.out ? 'bg-ink text-bg' : 'bg-surface-strong liquid:glass-rim'} ${m.pending ? 'opacity-50' : ''}`}
              >
                {m.body || <span className="italic opacity-70">Picture message. Open it in the phone's texting app to download it.</span>}
              </div>
            </div>
          ) : null}
          {m.held ? (
            <div className="flex justify-end gap-3 px-2 pb-2 text-[12px] text-muted">
              <span>{m.held.label}</span>
              <button onClick={m.held.drop} className="hover:text-ink">
                Don't send
              </button>
            </div>
          ) : m.pending ? (
            <div className="px-2 pb-2 text-right text-[12px] text-muted">Sending</div>
          ) : marks[i].time ? (
            <div className={`px-2 pb-2 text-[12px] text-muted ${m.out ? 'text-right' : ''}`}>{marks[i].time}</div>
          ) : null}
        </motion.div>
      ))}
    </AnimatePresence>
  )
})

function Conversation({
  open,
  onBack,
  onSent,
  onPick,
  onLoaded,
}: {
  open: Open
  onBack: () => void
  onSent: (addresses: string[]) => void
  onPick: (name: string, number: string) => void
  /** Which thread's texts are on screen now and the newest of them, once they loaded; null while they load or failed. */
  onLoaded: (shown: ShownTexts | null) => void
}) {
  const toast = useToast()
  const hasMms = useHasFeature('mms')
  const [address, setAddress] = useState(open.address)
  const [text, setText] = useState('')
  const [sending, setSending] = useState(false)
  // Pictures from this computer for the next text, as paths.
  const [attached, setAttached] = useState<string[]>([])
  const fileInput = useRef<HTMLInputElement>(null)
  // Sent texts the phone has not stored yet, shown faded until it has.
  const [outbox, setOutbox] = useState<Outgoing[]>([])
  const [messages, reload] = useRequest('sms.messages', open.threadId ? { threadId: open.threadId, limit: 80 } : null)
  const shownId = open.threadId && messages.state === 'ready' ? String(open.threadId) : null
  const newest = messages.state === 'ready' ? newestTime(messages.data.messages) : null
  useEffect(() => {
    onLoaded(shownId === null ? null : { threadId: shownId, newest })
    return () => onLoaded(null)
  }, [shownId, newest])
  const end = useRef<HTMLDivElement>(null)
  const choosing = !open.threadId && !open.name && !open.compose
  // Several numbers, split by commas, start a group text; contacts search the one being typed.
  const typed = address.slice(address.lastIndexOf(',') + 1).replace(/^.*;/, '')
  const { contacts, denied } = useContactSearch(typed, choosing)
  const group = (open.addresses?.length ?? 0) > 1
  const stored = useMemo(() => (messages.state === 'ready' ? [...messages.data.messages].sort((a, b) => a.time - b.time) : []), [messages])
  // Texts sent while the phone was away wait for it here, after the rest.
  const phoneName = useSnapshotPart((s) => s.phone?.name || 'the phone')
  const phoneHere = useSnapshotPart((s) => !!s.phone?.connected)
  const held = useHeld((h) => h.t === 'sms.send' && !group && !!open.address && sameNumber(h.params.address, open.address))
  usePush((event) => {
    if (event.type !== 'heldSent' || event.held.t !== 'sms.send' || !held.some((h) => h.id === event.held.id)) return
    setOutbox((o) => [...o, { id: event.held.id, body: heldText(event.held), time: Date.now(), pictures: 0 }])
    followUp(reload)
  })
  const waiting = useMemo(
    () => [
      ...outbox.filter((o) => !stored.some((m) => m.out && m.body === o.body && m.time >= o.time - 60_000)),
      ...held.map((h) => ({
        id: h.id,
        body: heldText(h),
        time: h.at,
        pictures: 0,
        held: { label: `Waits for ${phoneName}`, drop: () => void calm.invoke('heldDrop', h.id) },
      })),
    ],
    [outbox, stored, held, phoneName],
  )
  const list = useMemo(() => bubbleList(stored, waiting), [stored, waiting])
  // Day labels say Today and Yesterday, so they are worked out again when the date changes.
  const today = new Date().toDateString()
  const marks = useMemo(() => threadMarks(list), [list, today])
  const choose = (name: string, number: string) => {
    // With a number typed already, a picked contact joins the group instead of opening their thread.
    const before = address.slice(0, Math.max(address.lastIndexOf(','), address.lastIndexOf(';')) + 1)
    if (before.trim()) setAddress(`${before} ${number}, `)
    else onPick(name, number)
  }
  const attach = (paths: string[]) => {
    const all = [...attached, ...paths.filter((p) => p && !attached.includes(p))]
    if (all.length > MAX_ATTACHMENTS) toast(`A picture text can carry ${MAX_ATTACHMENTS} files at most`)
    setAttached(all.slice(0, MAX_ATTACHMENTS))
  }

  useLayoutEffect(() => {
    end.current?.scrollIntoView({ block: 'end' })
  }, [list.length])

  const send = async () => {
    const body = text.trim()
    const to = group ? open.addresses! : choosing ? splitAddresses(address) : [address.trim()].filter(Boolean)
    const paths = attached
    if ((!body && !paths.length) || !to.length) return
    // One person and only words go as a plain SMS; a group or a picture goes as MMS.
    const mms = to.length > 1 || paths.length > 0
    if (mms && !phoneHere) {
      toast(`Group and picture texts send only while ${phoneName} is connected`)
      return
    }
    if (mms && !hasMms) {
      toast('Group and picture texts need a newer CalmOS on the phone')
      return
    }
    setSending(true)
    try {
      let waits = false
      if (mms) {
        const outcome = await calm.invoke('mmsSend', { addresses: to, body, paths })
        if (!outcome.ok) throw new RequestError(outcome.code, outcome.msg)
      } else {
        // Away, a plain text waits for the phone and goes once it is back.
        waits = await replySend({ t: 'sms.send', params: { address: to[0], body } })
      }
      setText('')
      setAttached([])
      if (!waits) {
        setOutbox((o) => [...o, { id: crypto.randomUUID(), body, time: Date.now(), pictures: paths.length }])
        followUp(reload)
        onSent(to)
      }
    } catch (error) {
      const words = failWords(error, mms ? 'mms.send' : 'sms.send', phoneName)
      toast(words.text, undefined, words.detail ?? undefined)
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
            <div className="truncate text-[17px]">{threadTitle(open)}</div>
            {group ? (
              <div className="truncate text-[12.5px] text-muted">{open.addresses!.length} people</div>
            ) : open.name ? (
              <div className="truncate text-[12.5px] text-muted">{open.address}</div>
            ) : null}
          </div>
        ) : (
          <input
            autoFocus
            value={address}
            onChange={(e) => setAddress(e.target.value)}
            placeholder={hasMms ? 'Names or numbers, split by commas' : 'Name or phone number'}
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
                <Row key={`${contact.name}-${number}`} title={contact.name} sub={number} onClick={() => choose(contact.name, number)} />
              )),
            )}
          </Group>
        ) : null}
        <Bubbles list={list} marks={marks} group={group} />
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
            placeholder={attached.length ? 'Add a message' : 'Text message'}
            trailing={
              <>
                {hasMms ? (
                  <>
                    <input
                      ref={fileInput}
                      type="file"
                      multiple
                      accept="image/*"
                      className="hidden"
                      onChange={(e) => {
                        attach([...(e.target.files ?? [])].map((f) => calm.pathForFile(f)))
                        e.target.value = ''
                      }}
                    />
                    <RoundButton icon={Image01Icon} label="Add pictures" size={38} disabled={sending} onClick={() => fileInput.current?.click()} />
                  </>
                ) : null}
                <RoundButton
                  icon={ArrowUp02Icon}
                  label={phoneHere ? 'Send' : `Send when ${phoneName} is back`}
                  size={38}
                  active={!!text.trim() || attached.length > 0}
                  disabled={sending}
                  onClick={() => void send()}
                />
              </>
            }
          />
          {attached.length ? (
            <div className="flex flex-wrap gap-1.5 px-3 pt-2">
              {attached.map((path) => (
                <span key={path} className="flex max-w-[220px] items-center gap-1 rounded-full bg-surface px-2.5 py-1 text-[12.5px] liquid:glass">
                  <span className="truncate">{path.split(/[\\/]/).pop()}</span>
                  <button aria-label="Remove" onClick={() => setAttached((a) => a.filter((p) => p !== path))} className="text-ink/50 hover:text-ink">
                    <Icon icon={Cancel01Icon} size={14} />
                  </button>
                </span>
              ))}
            </div>
          ) : null}
        </div>
      </div>
    </div>
  )
}

/** A picture in a text shows as a small preview; anything else as its name. Either opens on this computer. */
function Attachment({ part }: { part: MmsPart }) {
  const toast = useToast()
  const picture = part.mime.startsWith('image/')
  // From the computer's image cache, so the phone sends each thumbnail once. Away, a new URL once it is back asks again.
  const url = useImageUrl('mms', picture ? part.partId : undefined)
  const connected = useSnapshotPart((s) => !!s.phone?.connected)
  const src = url && (connected ? url : `${url}?away`)
  const [thumb, setThumb] = useState<{ src: string; width: number } | null>(null)
  const [failed, setFailed] = useState<string | null>(null)
  const name = part.name || (picture ? `picture.${part.mime.split('/')[1] || 'jpg'}` : 'attachment')
  const openIt = () =>
    void calm.invoke('smsOpenPart', part.partId, name).then((ok) => {
      if (!ok) toast('Could not open it from the phone')
    })
  if (src && failed !== src) {
    const ready = thumb?.src === src
    return (
      <button
        onClick={openIt}
        title="Open"
        className={`overflow-hidden rounded-[16px] ${ready ? '' : 'h-[160px] w-[200px] motion-safe:animate-pulse bg-ink/[0.07]'}`}
      >
        <img
          src={src}
          alt=""
          draggable={false}
          onLoad={(e) => setThumb({ src, width: Math.min(240, e.currentTarget.naturalWidth || 240) })}
          onError={() => setFailed(src)}
          style={ready ? { width: thumb.width } : undefined}
          className={ready ? 'block object-cover' : 'hidden'}
        />
      </button>
    )
  }
  return (
    <button onClick={openIt} className="flex max-w-[260px] items-center gap-2 rounded-[16px] bg-surface-strong px-3 py-2 text-[13.5px] liquid:glass-rim">
      <Icon icon={picture ? Image01Icon : File01Icon} size={18} className="shrink-0 text-ink/60" />
      <span className="truncate">{name}</span>
    </button>
  )
}
