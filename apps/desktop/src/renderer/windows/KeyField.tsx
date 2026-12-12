import { type RefObject, useEffect, useRef, useState } from 'react'
import { FieldText, type InputBatch } from '../lib/typing'
import './keyfield.css'

/**
 * The keyboard's way into the phone while the computer controls it: a hidden
 * field that keeps the keyboard's focus, so the computer's input method
 * (another script, a dead key, an accent held down, the emoji picker) works
 * as in any text box. What it makes goes to the phone as text once it is
 * done; a composition still open shows as a hint near the bottom of the
 * screen. Keys that are not text never reach the field (useControl sends them).
 */
export interface KeyField {
  el: RefObject<HTMLTextAreaElement | null>
  /** An input method's text still being composed, for the hint. */
  composing: string | null
  /** The phone's cursor moved (a key, a tap, a paste): the field starts again empty. */
  reset: () => void
  /** Gives the field the keyboard again. */
  focus: () => void
}

export function useKeyField(on: boolean, batch: RefObject<InputBatch | null>): KeyField {
  const el = useRef<HTMLTextAreaElement>(null)
  const text = useRef(new FieldText())
  const [composing, setComposing] = useState<string | null>(null)

  const focus = () => {
    const field = el.current
    if (field && document.activeElement !== field) field.focus({ preventScroll: true })
  }

  const reset = () => {
    const field = el.current
    // An open composition stays the input method's until it ends.
    if (text.current.composing) return
    text.current.reset()
    if (field) field.value = ''
  }

  useEffect(() => {
    const field = el.current
    if (!on || !field) return
    const fieldText = text.current
    fieldText.reset()
    fieldText.composing = false
    field.value = ''

    const commit = () => {
      const op = fieldText.change(field.value)
      if (op) batch.current?.text(op.text, op.replace)
      const kept = fieldText.keep(field.value)
      if (kept !== null) field.value = kept
    }
    const onInput = (e: Event) => {
      if ((e as InputEvent).isComposing || fieldText.composing) return
      commit()
    }
    const onStart = () => {
      fieldText.composing = true
    }
    const onUpdate = (e: CompositionEvent) => setComposing(e.data || null)
    const onEnd = () => {
      fieldText.composing = false
      setComposing(null)
      commit()
    }
    // A click on the phone's screen takes the focus from the field; it comes back, unless a frame button took it.
    const onBlur = () => {
      setTimeout(() => {
        const active = document.activeElement
        if (document.hasFocus() && (!active || active === document.body)) focus()
      }, 0)
    }
    const onWindowFocus = () => {
      const active = document.activeElement
      if (!active || active === document.body) focus()
    }
    field.addEventListener('input', onInput)
    field.addEventListener('compositionstart', onStart)
    field.addEventListener('compositionupdate', onUpdate)
    field.addEventListener('compositionend', onEnd)
    field.addEventListener('blur', onBlur)
    window.addEventListener('focus', onWindowFocus)
    focus()
    return () => {
      field.removeEventListener('input', onInput)
      field.removeEventListener('compositionstart', onStart)
      field.removeEventListener('compositionupdate', onUpdate)
      field.removeEventListener('compositionend', onEnd)
      field.removeEventListener('blur', onBlur)
      window.removeEventListener('focus', onWindowFocus)
      setComposing(null)
    }
  }, [on])

  return { el, composing, reset, focus }
}

/** The hidden field, and the hint while the input method composes. Inside the phone's screen, near its bottom. */
export function KeyFieldView({ field }: { field: KeyField }) {
  return (
    <>
      <textarea
        ref={field.el}
        className="mf-keys"
        aria-label="Type on the phone"
        autoComplete="off"
        autoCorrect="off"
        autoCapitalize="off"
        spellCheck={false}
        tabIndex={-1}
        rows={1}
      />
      {field.composing ? (
        <div className="mf-compose" aria-hidden>
          {field.composing}
        </div>
      ) : null}
    </>
  )
}
