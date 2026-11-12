import {
  Add01Icon,
  AiBrain01Icon,
  ArrowDown01Icon,
  ArrowUp02Icon,
  Cancel01Icon,
  CancelCircleIcon,
  CheckmarkCircle02Icon,
  File01Icon,
  Image01Icon,
  Wrench01Icon,
} from '@hugeicons/core-free-icons'
import { AnimatePresence, motion } from 'motion/react'
import { useEffect, useLayoutEffect, useRef, useState, type ReactNode } from 'react'
import type { ChatAttachment, ChatMessage, ChatStep } from '../../shared/protocol'
import { calm, useImageUrl } from '../lib/calm'
import { Icon, RoundButton } from './kit'

/** The phone's riseIn: fade and a 12 px lift over 320 ms. */
export const riseIn = {
  initial: { opacity: 0, y: 12 },
  animate: { opacity: 1, y: 0 },
  transition: { duration: 0.32, ease: [0.4, 0, 0.2, 1] },
} as const

/** A sent message flies up from the composer, like the phone's spring (damping 0.86). */
export const flyUp = {
  initial: { opacity: 0, y: 56 },
  animate: { opacity: 1, y: 0 },
  transition: { type: 'spring', stiffness: 320, damping: 31 },
} as const

type StepMessage = Extract<ChatMessage, { role: 'step' }>

/** One row of the conversation, as the phone groups it: a message, or the steps before an answer. */
export type ChatRow =
  | { kind: 'message'; key: string; message: Exclude<ChatMessage, StepMessage>; streaming?: boolean }
  | { kind: 'work'; key: string; steps: ChatStep[]; startedAt: number; endedAt: number; live: boolean }

/**
 * Groups steps into work blocks and keys rows by turn, so a live turn and the
 * saved one that replaces it keep the same keys and do not animate twice.
 */
export function chatRows(messages: ChatMessage[], liveFrom: number | null, busy: boolean): ChatRow[] {
  const rows: ChatRow[] = []
  let turn = 'start'
  let works = 0
  let answers = 0
  let pending: StepMessage[] = []
  let before: ChatMessage | null = null

  const flush = (next: ChatMessage | null) => {
    if (!pending.length) return
    rows.push({
      kind: 'work',
      key: `${turn}:w${works++}`,
      steps: pending,
      startedAt: before?.role === 'user' ? before.time : pending[0].time,
      endedAt: next?.time ?? pending.at(-1)!.time,
      live: next === null && busy,
    })
    pending = []
  }

  messages.forEach((message, index) => {
    if (message.role === 'step') {
      pending.push(message)
      return
    }
    flush(message)
    if (message.role === 'user') {
      turn = `u${index}`
      works = 0
      answers = 0
      rows.push({ kind: 'message', key: turn, message })
    } else {
      const live = liveFrom !== null && index >= liveFrom
      rows.push({ kind: 'message', key: `${turn}:a${answers++}`, message, streaming: live && busy && index === messages.length - 1 })
    }
    before = message
  })
  if (pending.length) flush(null)
  else if (busy && before && (before as ChatMessage).role === 'user') {
    rows.push({ kind: 'work', key: `${turn}:w0`, steps: [], startedAt: (before as ChatMessage).time, endedAt: 0, live: true })
  }
  return rows
}

// ---- thinking and tool steps ----------------------------------------------

function seconds(ms: number) {
  return Math.max(1, Math.round(ms / 1000))
}

/** "Thinking", "Thinking · 4s" after 3 s, then "Thought for 6s"; steps fold away a second after the answer. */
export function WorkBlock({ steps, startedAt, endedAt, live }: { steps: ChatStep[]; startedAt: number; endedAt: number; live: boolean }) {
  const [open, setOpen] = useState(live)
  const [touched, setTouched] = useState(false)
  const [now, setNow] = useState(Date.now())

  useEffect(() => {
    if (!live) return
    const timer = setInterval(() => setNow(Date.now()), 1000)
    return () => clearInterval(timer)
  }, [live])
  useEffect(() => {
    if (live || touched || !open) return
    const timer = setTimeout(() => setOpen(false), 1000)
    return () => clearTimeout(timer)
  }, [live, touched, open])

  const elapsed = now - startedAt
  const label = live
    ? elapsed >= 3000 && startedAt > 0
      ? `Thinking · ${seconds(elapsed)}s`
      : 'Thinking'
    : startedAt > 0 && endedAt > startedAt
      ? `Thought for ${seconds(endedAt - startedAt)}s`
      : 'Thought'
  const canOpen = steps.length > 0

  return (
    <div className="py-1">
      <button
        disabled={!canOpen}
        onClick={() => {
          setTouched(true)
          setOpen((o) => !o)
        }}
        className="-ml-1 flex items-center gap-2 rounded-full px-1 py-1 text-[14px] text-ink/55 transition-colors enabled:hover:text-ink"
      >
        <Icon icon={AiBrain01Icon} size={17} />
        <span>{label}</span>
        {canOpen ? (
          <motion.span animate={{ rotate: open ? 180 : 0 }} transition={{ duration: 0.2 }} className="grid place-items-center">
            <Icon icon={ArrowDown01Icon} size={15} />
          </motion.span>
        ) : null}
      </button>
      <AnimatePresence initial={false}>
        {open && canOpen ? (
          <motion.div
            initial={{ height: 0, opacity: 0 }}
            animate={{ height: 'auto', opacity: 1 }}
            exit={{ height: 0, opacity: 0 }}
            transition={{ duration: 0.24, ease: [0.4, 0, 0.2, 1] }}
            className="overflow-hidden"
          >
            <div className="pb-1 pt-1.5">
              {steps.map((step, index) => (
                <StepRow key={index} step={step} last={index === steps.length - 1} />
              ))}
            </div>
          </motion.div>
        ) : null}
      </AnimatePresence>
    </div>
  )
}

const stepIcon = (step: ChatStep) => {
  if (step.kind === 'thought') return AiBrain01Icon
  if (step.state === 'failed') return CancelCircleIcon
  return step.state === 'active' ? Wrench01Icon : CheckmarkCircle02Icon
}

function StepRow({ step, last }: { step: ChatStep; last: boolean }) {
  const tone = step.state === 'active' ? 'text-ink/90' : step.state === 'failed' ? 'text-ink/55' : 'text-ink/70'
  return (
    <motion.div {...riseIn} className="flex gap-2.5">
      <div className="flex w-[17px] shrink-0 flex-col items-center">
        <Icon icon={stepIcon(step)} size={16} className={`mt-[3px] ${tone}`} />
        {!last ? <div className="my-1 w-px flex-1 bg-ink/15" /> : null}
      </div>
      <div className={`min-w-0 flex-1 ${last ? '' : 'pb-3'}`}>
        <div className={`text-[14px] leading-[1.45] ${tone}`}>{step.label}</div>
        {step.detail ? <div className="selectable pt-0.5 text-[13px] leading-[1.45] text-ink/45">{step.detail}</div> : null}
      </div>
    </motion.div>
  )
}

// ---- attachments ------------------------------------------------------------

/** Previews of photos this computer sent, by attachment id. */
const primed = new Map<string, string>()

/** A photo this computer just sent already has a preview; use it as the thumbnail. */
export function primeThumb(id: string, url: string) {
  primed.set(id, url)
}

/** A file being sent, shown in the sent message until the phone saves it. Its id is its path; toDrafts primed its thumbnail. */
export function draftAttachment(draft: Draft): ChatAttachment {
  return { id: draft.path, kind: draft.image ? 'image' : 'file', name: draft.name, mime: '', size: draft.size }
}

/** A sent photo's thumbnail: its local preview, else the phone's, kept on disk (see shared/items.ts). */
function useChatThumb(id: string): string | null {
  const fromPhone = useImageUrl('chat', id)
  return primed.get(id) ?? fromPhone
}

export function fileSize(bytes: number) {
  if (bytes < 1024) return `${bytes} B`
  if (bytes < 1024 * 1024) return `${Math.round(bytes / 1024)} KB`
  return `${(bytes / (1024 * 1024)).toFixed(1)} MB`
}

function typeLabel(name: string) {
  return name.includes('.') ? name.split('.').pop()!.toUpperCase() : 'File'
}

/** A sent message's photos and files, right-aligned above its text: one photo keeps its shape, several sit as tiles. */
export function MessageAttachments({ attachments }: { attachments: ChatAttachment[] }) {
  const photos = attachments.filter((a) => a.kind === 'image')
  const files = attachments.filter((a) => a.kind === 'file')
  return (
    <div className="flex flex-col items-end gap-1.5">
      {photos.length === 1 ? (
        <SentPhoto attachment={photos[0]} single />
      ) : photos.length ? (
        <div className="flex max-w-[80%] flex-wrap justify-end gap-1.5">
          {photos.map((p) => (
            <SentPhoto key={p.id} attachment={p} />
          ))}
        </div>
      ) : null}
      {files.map((f) => (
        <FileChip key={f.id} name={f.name} sub={`${typeLabel(f.name)} · ${fileSize(f.size)}`} onClick={() => void calm.invoke('chatOpenFile', f.id, f.name)} />
      ))}
    </div>
  )
}

function SentPhoto({ attachment, single = false }: { attachment: ChatAttachment; single?: boolean }) {
  const src = useChatThumb(attachment.id)
  const [failed, setFailed] = useState<string | null>(null)
  const ratio = attachment.w && attachment.h ? Math.min(2, Math.max(0.5, attachment.w / attachment.h)) : 1
  const style = single ? { width: ratio >= 1 ? 240 : 240 * ratio, height: ratio >= 1 ? 240 / ratio : 240 } : { width: 96, height: 96 }
  return (
    <button
      title={attachment.name}
      onClick={() => void calm.invoke('chatOpenFile', attachment.id, attachment.name)}
      style={style}
      className="grid shrink-0 place-items-center overflow-hidden rounded-[18px] bg-ink/[0.08]"
    >
      {src && failed !== src ? (
        <img src={src} alt="Photo" decoding="async" onError={() => setFailed(src)} className="h-full w-full object-cover" draggable={false} />
      ) : <Icon icon={Image01Icon} size={22} className="text-ink/45" />}
    </button>
  )
}

export function FileChip({ name, sub, onClick, trailing }: { name: string; sub: string; onClick?: () => void; trailing?: ReactNode }) {
  const Tag = onClick ? 'button' : 'div'
  return (
    <Tag onClick={onClick} className="flex max-w-[280px] items-center gap-2.5 rounded-[18px] bg-surface py-2.5 pl-3.5 pr-3 text-left liquid:glass-rim">
      <Icon icon={File01Icon} size={20} className="shrink-0 text-ink/75" />
      <div className="min-w-0 flex-1">
        <div className="truncate text-[14px]">{name}</div>
        <div className="truncate text-[12.5px] text-ink/45">{sub}</div>
      </div>
      {trailing}
    </Tag>
  )
}

// ---- composer -----------------------------------------------------------------

/**
 * Liquid glass only: what scrolls under a floating composer blurs out softly.
 * Same look as `scroll-edge-bottom`, but a real element under the field rather
 * than a z-index -1 ::before, which Chromium draws over the field once a
 * composited layer (a code block that scrolls sideways, a row mid-animation)
 * sits under it. Its parent must be positioned and the field after it `relative`.
 */
export function ScrollEdge() {
  return (
    <div
      aria-hidden
      className="pointer-events-none absolute inset-0 hidden backdrop-blur-[6px] [mask-image:linear-gradient(to_top,#000_30%,transparent)] liquid:block"
    />
  )
}

export interface Draft {
  path: string
  name: string
  size: number
  image: boolean
  preview?: string
}

const MAX_FILES = 10
const MAX_BYTES = 20 * 1024 * 1024
const ACCEPT = 'image/*,.pdf,.txt,.md,.csv,.json'

/** Files from the picker or a drop, checked the way the phone checks them. */
export function toDrafts(files: File[], current: Draft[]): { drafts: Draft[]; problem: string | null } {
  const drafts = [...current]
  let problem: string | null = null
  for (const file of files) {
    if (drafts.length >= MAX_FILES) {
      problem = `Up to ${MAX_FILES} photos or files at a time`
      break
    }
    if (file.size > MAX_BYTES) {
      problem = `${file.name} is over 20 MB`
      continue
    }
    const image = file.type.startsWith('image/')
    if (!image && !/\.(pdf|txt|md|csv|json)$/i.test(file.name) && !file.type.startsWith('text/')) {
      problem = `Can't attach ${file.name}. Photos, PDFs and text files work.`
      continue
    }
    const path = calm.pathForFile(file)
    if (!path || drafts.some((d) => d.path === path)) continue
    const preview = image ? URL.createObjectURL(file) : undefined
    if (preview) primeThumb(path, preview)
    drafts.push({ path, name: file.name, size: file.size, image, preview })
  }
  return { drafts, problem }
}

/** The phone's composer: "+" inside the pill, a growing field, a round send button that fills when there is something to send. */
export function Composer({
  value,
  onChange,
  drafts,
  onDrafts,
  onProblem,
  onSend,
  placeholder,
  busy,
  autoFocus,
}: {
  value: string
  onChange: (value: string) => void
  drafts: Draft[]
  onDrafts: (drafts: Draft[]) => void
  onProblem: (problem: string | null) => void
  onSend: () => void
  placeholder: string
  busy: boolean
  autoFocus?: boolean
}) {
  const field = useRef<HTMLTextAreaElement>(null)
  const picker = useRef<HTMLInputElement>(null)
  const ready = (!!value.trim() || drafts.length > 0) && !busy

  useLayoutEffect(() => {
    const el = field.current
    if (!el) return
    el.style.height = '0px'
    el.style.height = `${Math.min(el.scrollHeight, 200)}px`
    el.style.overflowY = el.scrollHeight > 200 ? 'auto' : 'hidden'
  }, [value])

  return (
    <div className="rounded-[26px] bg-surface transition-colors focus-within:bg-surface-strong liquid:glass liquid:focus-within:bg-surface-strong">
      {drafts.length ? (
        <div className="flex gap-2 overflow-x-auto px-3 pt-3">
          {drafts.map((d) => (
            <div key={d.path} className="relative shrink-0">
              {d.image ? (
                <img src={d.preview} alt={d.name} className="h-16 w-16 rounded-[12px] object-cover" draggable={false} />
              ) : (
                <FileChip name={d.name} sub={`${typeLabel(d.name)} · ${fileSize(d.size)}`} />
              )}
              <button
                aria-label={`Remove ${d.name}`}
                title="Remove"
                onClick={() => onDrafts(drafts.filter((x) => x !== d))}
                className="absolute -right-1.5 -top-1.5 grid h-5 w-5 place-items-center rounded-full bg-ink text-bg"
              >
                <Icon icon={Cancel01Icon} size={12} strokeWidth={2} />
              </button>
            </div>
          ))}
        </div>
      ) : null}
      <div className="flex min-h-[52px] items-end gap-1 py-[7px] pl-[7px] pr-[7px]">
        <button
          aria-label="Add photos or files"
          title="Add photos or files"
          onClick={() => picker.current?.click()}
          className="grid h-[38px] w-[38px] shrink-0 place-items-center rounded-full text-ink/70 transition-colors hover:bg-ink/[0.08] hover:text-ink"
        >
          <Icon icon={Add01Icon} size={21} />
        </button>
        <input
          ref={picker}
          type="file"
          multiple
          accept={ACCEPT}
          className="hidden"
          onChange={(e) => {
            const { drafts: next, problem } = toDrafts([...(e.target.files ?? [])], drafts)
            onDrafts(next)
            onProblem(problem)
            e.target.value = ''
          }}
        />
        <textarea
          ref={field}
          rows={1}
          value={value}
          autoFocus={autoFocus}
          placeholder={placeholder}
          onChange={(e) => onChange(e.target.value)}
          onKeyDown={(e) => {
            if (e.key === 'Enter' && !e.shiftKey && !e.nativeEvent.isComposing) {
              e.preventDefault()
              if (ready) onSend()
            }
          }}
          className="selectable min-w-0 flex-1 resize-none self-center bg-transparent py-[7px] pl-1 text-[15.5px] leading-[1.45] outline-none"
        />
        <RoundButton icon={ArrowUp02Icon} label="Send" size={38} active={ready} disabled={!ready} onClick={onSend} />
      </div>
    </div>
  )
}
