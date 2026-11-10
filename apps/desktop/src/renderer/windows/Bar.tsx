import { AiBrain01Icon, ArrowUp02Icon } from '@hugeicons/core-free-icons'
import { AnimatePresence, motion } from 'motion/react'
import { useEffect, useLayoutEffect, useRef, useState } from 'react'
import type { AssistantAnswer } from '../../shared/protocol'
import { calm, request, useHasFeature, useSnapshot } from '../lib/calm'
import { useAssistantStream } from '../lib/stream'
import { Icon, RoundButton, softSpring } from '../ui/kit'

/** The global-shortcut bar: one line like the phone's assistant pill, answers grow below it. */
export function Bar() {
  const phone = useSnapshot().phone
  const has = useHasFeature('assistant')
  const [text, setText] = useState('')
  const [asked, setAsked] = useState<string | null>(null)
  const [answer, setAnswer] = useState<AssistantAnswer | null>(null)
  const stream = useAssistantStream()
  const box = useRef<HTMLDivElement>(null)
  const input = useRef<HTMLInputElement>(null)

  useLayoutEffect(() => {
    const el = box.current
    if (!el) return
    const observer = new ResizeObserver(() => void calm.invoke('resizeBar', el.offsetHeight + 24))
    observer.observe(el)
    return () => observer.disconnect()
  }, [])

  useEffect(() => {
    const focus = () => input.current?.focus()
    const onKey = (e: KeyboardEvent) => {
      if (e.key === 'Escape') void calm.invoke('hideBar')
    }
    window.addEventListener('focus', focus)
    window.addEventListener('keydown', onKey)
    focus()
    return () => {
      window.removeEventListener('focus', focus)
      window.removeEventListener('keydown', onKey)
    }
  }, [])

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

  const offline = !phone?.connected
  const placeholder = offline ? 'Your phone is away' : has ? 'Ask your phone' : 'The assistant is off on the phone'
  const shown = stream.text || (stream.busy ? '' : null)

  return (
    <div className="p-3">
      <div ref={box} className="overflow-hidden rounded-[26px] bg-bg shadow-[0_12px_40px_rgba(0,0,0,0.35),0_0_0_1px_var(--surface-strong)]">
        <div className="flex h-14 items-center gap-3 pl-5 pr-2">
          <Icon icon={AiBrain01Icon} size={21} className="shrink-0 text-ink/70" />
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
              <div className="scroll max-h-[400px] px-5 pb-4 pt-3">
                <div className="pb-1.5 text-[12.5px] text-ink/45">{asked}</div>
                {stream.error ? (
                  <div className="text-[14.5px] text-ink/70">{stream.error}</div>
                ) : (
                  <div className={`selectable whitespace-pre-wrap break-words text-[14.5px] leading-relaxed ${answer?.failed ? 'text-ink/60' : ''}`}>
                    {shown || 'Thinking'}
                  </div>
                )}
                {answer?.choices?.length ? (
                  <div className="flex flex-col gap-1.5 pt-3">
                    {answer.choices.map((c) => (
                      <button
                        key={c.id}
                        onClick={() => void ask({ choice: c.id })}
                        className="rounded-[14px] bg-surface px-3.5 py-2 text-left transition-colors hover:bg-surface-strong"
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
                        {url.replace(/^https?:\/\/(www\.)?/, '')}
                      </button>
                    ))}
                  </div>
                ) : null}
                <div className="flex justify-end pt-2">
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
