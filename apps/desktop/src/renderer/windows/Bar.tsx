import { ArrowUp02Icon } from '@hugeicons/core-free-icons'
import { useHotkey } from '@tanstack/react-hotkeys'
import { AnimatePresence, motion } from 'motion/react'
import { useEffect, useLayoutEffect, useRef, useState } from 'react'
import type { AssistantAnswer } from '../../shared/protocol'
import { calm, request, useHasFeature, useSnapshotPart } from '../lib/calm'
import { useAssistantStream } from '../lib/stream'
import { RoundButton, softSpring } from '../ui/kit'
import { Markdown } from '../ui/Markdown'

/** The phone bar's spark: a four-point star that turns a quarter every 700 ms while it thinks. */
function Spark({ thinking }: { thinking: boolean }) {
  return (
    <motion.svg
      viewBox="0 0 16 16"
      width={18}
      height={18}
      className="shrink-0 text-ink/85"
      animate={thinking ? { rotate: [0, 90] } : { rotate: 0 }}
      transition={thinking ? { duration: 0.7, ease: [0.4, 0, 0.2, 1], repeat: Infinity } : { duration: 0.3 }}
    >
      <path d="M8 0Q9.76 6.24 16 8Q9.76 9.76 8 16Q6.24 9.76 0 8Q6.24 6.24 8 0Z" fill="currentColor" />
    </motion.svg>
  )
}

/** The global-shortcut bar: one line like the phone's assistant pill, answers grow below it. */
export function Bar() {
  const connected = useSnapshotPart((s) => !!s.phone?.connected)
  const has = useHasFeature('assistant')
  const [text, setText] = useState('')
  const [asked, setAsked] = useState<string | null>(null)
  const [answer, setAnswer] = useState<AssistantAnswer | null>(null)
  const stream = useAssistantStream()
  const box = useRef<HTMLDivElement>(null)
  const input = useRef<HTMLInputElement>(null)
  const [copied, setCopied] = useState(false)
  // The bar hides rather than closes; reopening it brings back the last question, selected.
  const last = useRef<string | null>(null)
  last.current = asked

  // The window is the card plus its shadow room, which Liquid glass drops (main/windows.ts).
  useLayoutEffect(() => {
    const el = box.current
    if (!el) return
    const observer = new ResizeObserver(() => void calm.invoke('resizeBar', el.offsetHeight))
    observer.observe(el, { box: 'border-box' })
    return () => observer.disconnect()
  }, [])

  useEffect(() => {
    const focus = () => {
      const field = input.current
      if (!field) return
      if (!field.value && last.current) {
        setText(last.current)
        requestAnimationFrame(() => field.select())
      }
      field.focus()
    }
    window.addEventListener('focus', focus)
    focus()
    return () => window.removeEventListener('focus', focus)
  }, [])
  useHotkey('Escape', () => void calm.invoke('hideBar'))

  const ask = async (params: { text?: string; choice?: string }) => {
    setAnswer(null)
    const result = await stream.run((tag) => request('assistant.ask', params, tag))
    if (result) setAnswer(result)
  }
  const submit = () => {
    const value = text.trim()
    if (!value || stream.busy) return
    setAsked(value)
    setText('')
    void ask({ text: value })
  }

  const offline = !connected
  const placeholder = offline ? 'Your phone is away' : has ? 'Ask your phone' : 'The assistant is off on the phone'
  // The final reply carries the whole answer; until then, what has streamed.
  const shown = answer?.text || stream.text || (stream.busy ? '' : null)

  return (
    <div ref={box} className="p-3 liquid:p-0">
      <div className="overflow-hidden rounded-[26px] bg-bg shadow-[0_12px_40px_rgba(0,0,0,0.35),0_0_0_1px_var(--surface-strong)] liquid:bg-[var(--page)] liquid:glass-rim">
        <div className="flex h-14 items-center gap-3 pl-5 pr-2">
          <Spark thinking={stream.busy && !stream.text} />
          <input
            ref={input}
            className="selectable min-w-0 flex-1 bg-transparent text-[16px] outline-none placeholder:text-ink/40"
            value={text}
            disabled={offline || !has}
            placeholder={placeholder}
            onChange={(e) => setText(e.target.value)}
            onKeyDown={(e) => {
              if (e.key === 'Enter') {
                e.preventDefault()
                submit()
              }
            }}
          />
          <RoundButton icon={ArrowUp02Icon} label="Ask" size={40} active={!!text.trim()} disabled={stream.busy || !text.trim()} onClick={submit} />
        </div>
        <AnimatePresence initial={false}>
          {asked && (shown !== null || stream.error) ? (
            <motion.div
              initial={{ height: 0, opacity: 0 }}
              animate={{ height: 'auto', opacity: 1 }}
              exit={{ height: 0, opacity: 0 }}
              transition={softSpring}
              className="border-t border-ink/[0.08]"
            >
              <div className="scroll max-h-[420px] px-5 pb-4 pt-3">
                <div className="selectable pb-1.5 text-[13px] text-ink/45">{asked}</div>
                {stream.error ? (
                  <div className="text-[15px] text-ink/70">{stream.error}</div>
                ) : shown ? (
                  <Markdown text={shown} className={`text-[15px] leading-[1.55] ${answer?.failed ? 'text-ink/60' : ''}`} />
                ) : (
                  <div className="text-[15px] text-ink/45">Thinking</div>
                )}
                {answer?.choices?.length ? (
                  <div className="flex flex-col gap-1.5 pt-3">
                    {answer.choices.map((c) => (
                      <button
                        key={c.id}
                        onClick={() => void ask({ choice: c.id })}
                        className="rounded-[14px] bg-surface px-3.5 py-2 text-left transition-colors hover:bg-surface-strong liquid:glass-rim"
                      >
                        <div className="text-[14px]">{c.label}</div>
                        {c.detail ? <div className="text-[12.5px] text-ink/50">{c.detail}</div> : null}
                      </button>
                    ))}
                  </div>
                ) : null}
                {answer?.sources?.length ? (
                  <div className="flex flex-wrap gap-x-3 gap-y-1 pt-3 text-[12.5px]">
                    {answer.sources.map((url) => (
                      <button key={url} onClick={() => void calm.invoke('openExternal', url)} className="max-w-[260px] truncate text-ink/50 underline-offset-2 hover:text-ink hover:underline">
                        {url.replace(/^https?:\/\/(www\.)?/, '').split('/')[0]}
                      </button>
                    ))}
                  </div>
                ) : null}
                <div className="flex justify-end gap-4 pt-2">
                  {shown ? (
                    <button
                      onClick={() => {
                        void navigator.clipboard.writeText(shown).then(() => {
                          setCopied(true)
                          setTimeout(() => setCopied(false), 1500)
                        })
                      }}
                      className="text-[12.5px] text-ink/45 hover:text-ink"
                    >
                      {copied ? 'Copied' : 'Copy'}
                    </button>
                  ) : null}
                  <button onClick={() => void calm.invoke('openMain', 'chats')} className="text-[12.5px] text-ink/45 hover:text-ink">
                    Open chats
                  </button>
                </div>
              </div>
            </motion.div>
          ) : null}
        </AnimatePresence>
      </div>
    </div>
  )
}
