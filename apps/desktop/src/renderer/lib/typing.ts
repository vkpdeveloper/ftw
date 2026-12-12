import type { ControlKey, ControlNav, InputKey, InputOp } from '../../shared/protocol'

/** A key part of control.input. */
export type KeyOp = Extract<InputOp, { key: InputKey }>
/** A text part of control.input. */
export type TextOp = Extract<InputOp, { text: string }>

/** What a key pressed in the mirror window does on the phone. */
export type TypingAction = { kind: 'key'; op: KeyOp } | { kind: 'nav'; action: ControlNav } | { kind: 'text'; text: string } | { kind: 'paste' }

/** The parts of a keydown that decide what it does. */
export interface KeyPress {
  key: string
  ctrlKey: boolean
  metaKey: boolean
  altKey: boolean
  shiftKey?: boolean
}

const NAMED: Record<string, InputKey> = {
  Backspace: 'backspace',
  Delete: 'delete',
  Enter: 'enter',
  Tab: 'tab',
  ArrowLeft: 'left',
  ArrowRight: 'right',
  ArrowUp: 'up',
  ArrowDown: 'down',
  Home: 'home',
  End: 'end',
  PageUp: 'page_up',
  PageDown: 'page_down',
}

/**
 * What a key pressed in the mirror window does on the phone, or null to leave
 * it to the computer (its own shortcuts, and keys the input method composes
 * with). On a Mac, Command is the shortcut key, Option moves and deletes by
 * word, and Command with the arrows goes to the ends of the line and of the
 * text; elsewhere Ctrl is the shortcut key and moves and deletes by word.
 * Shift with a moving key selects.
 */
export function typingKey(e: KeyPress, mac: boolean): TypingAction | null {
  const shift = e.shiftKey === true
  // Ctrl+Alt is AltGr on Windows and Linux keyboards, which types characters.
  const altGr = !mac && e.ctrlKey && e.altKey
  const command = mac ? e.metaKey : e.ctrlKey && !altGr
  const named = NAMED[e.key] as InputKey | undefined
  const key = (k: InputKey, by?: KeyOp['by']): TypingAction => ({ kind: 'key', op: { key: k, ...(shift ? { shift: true } : {}), ...(by ? { by } : {}) } })

  if (command) {
    // Command with Control or Option on a Mac is the system's (the emoji picker, window moves).
    if (mac && (e.ctrlKey || e.altKey)) return null
    switch (e.key.toLowerCase()) {
      case 'a':
        return shift ? null : { kind: 'key', op: { key: 'select_all' } }
      case 'c':
        return shift ? null : { kind: 'key', op: { key: 'copy' } }
      case 'x':
        return shift ? null : { kind: 'key', op: { key: 'cut' } }
      case 'v':
        // The computer's clipboard goes in as text either way.
        return { kind: 'paste' }
      case 'z':
        return { kind: 'key', op: { key: shift ? 'redo' : 'undo' } }
      case 'y':
        return mac || shift ? null : { kind: 'key', op: { key: 'redo' } }
    }
    if (!named) return null
    if (mac) {
      switch (named) {
        case 'left':
          return key('home')
        case 'right':
          return key('end')
        case 'up':
          return key('home', 'doc')
        case 'down':
          return key('end', 'doc')
        case 'backspace':
        case 'delete':
          return key(named, 'line')
      }
      return null
    }
    switch (named) {
      case 'left':
      case 'right':
      case 'backspace':
      case 'delete':
        return key(named, 'word')
      case 'home':
      case 'end':
        return key(named, 'doc')
    }
    return null
  }
  // Ctrl on a Mac and the Windows key elsewhere are the computer's.
  if ((e.ctrlKey && !altGr) || e.metaKey) return null
  // Alt alone on Windows and Linux opens the computer's menus.
  if (e.altKey && !altGr && !mac) return null
  if (named) {
    if (e.altKey && mac) {
      switch (named) {
        case 'left':
        case 'right':
        case 'backspace':
        case 'delete':
          return key(named, 'word')
      }
    }
    return key(named)
  }
  if (e.key === 'Escape') return shift || e.altKey ? null : { kind: 'nav', action: 'back' }
  // One printable character, space included; dead keys and names like "Shift" are longer.
  if ([...e.key].length === 1) return { kind: 'text', text: e.key }
  return null
}

/** Whether a held key's repeats go to the phone: typing and moving do, a shortcut done once (copy, back) does not. */
export function repeats(action: TypingAction): boolean {
  if (action.kind === 'text') return true
  if (action.kind !== 'key') return false
  return !ONCE.has(action.op.key)
}

const ONCE = new Set<InputKey>(['select_all', 'copy', 'cut'])

/** The longest text one part carries (the phone's limit for control.text). */
export const MAX_TEXT = 4000
/** A held key's presses gathered into one part, at most (the phone's limit). */
export const MAX_COUNT = 100
/** Characters before the cursor one part may take back, at most (the phone's limit). */
export const MAX_REPLACE = 64
/** One message carries at most this many parts, and this much text. */
export const MAX_OPS = 150
export const MAX_SEND_TEXT = 16_000

/** [text] in pieces of at most [max] UTF-16 units, never splitting a character's surrogate pair. */
export function textPieces(text: string, max = MAX_TEXT): string[] {
  const out: string[] = []
  let at = 0
  while (at < text.length) {
    let end = Math.min(text.length, at + max)
    if (end < text.length && isHigh(text.charCodeAt(end - 1))) end--
    out.push(text.slice(at, end))
    at = end
  }
  return out
}

const isHigh = (unit: number) => unit >= 0xd800 && unit <= 0xdbff

const sameKey = (a: KeyOp, b: KeyOp) => a.key === b.key && !!a.shift === !!b.shift && a.by === b.by

/**
 * Adds [next] to the parts waiting to go: text joins the text before it (a
 * take back of text not sent yet is done here), and a key pressed again
 * counts on the part before it, so a burst of typing or a held key goes as
 * one part.
 */
export function addOp(ops: InputOp[], next: InputOp): void {
  const last = ops[ops.length - 1]
  if ('text' in next) {
    const replace = next.replace ?? 0
    if (last && 'text' in last && replace <= last.text.length && last.text.length - replace + next.text.length <= MAX_TEXT) {
      last.text = last.text.slice(0, last.text.length - replace) + next.text
      if (!last.text && !last.replace) ops.pop()
      return
    }
    if (next.text || replace) ops.push(replace ? { text: next.text, replace } : { text: next.text })
    return
  }
  if (last && 'key' in last && sameKey(last, next) && repeats({ kind: 'key', op: next })) {
    const count = (last.count ?? 1) + (next.count ?? 1)
    if (count <= MAX_COUNT) {
      last.count = count
      return
    }
  }
  ops.push({ ...next })
}

/** The next frame, or a moment later if the window draws no frames (hidden behind others). */
export function nextFrame(run: () => void): void {
  let done = false
  const go = () => {
    if (done) return
    done = true
    run()
  }
  const frame = (globalThis as { requestAnimationFrame?: (callback: () => void) => unknown }).requestAnimationFrame
  if (frame) frame(go)
  setTimeout(go, 34)
}

/**
 * The keyboard's input gathered for the phone: what is typed within a frame
 * goes in one message, and what is typed while a message is on its way joins
 * the next one, so typing fast never queues up behind the phone. [deliver]
 * queues one send, which takes what has gathered when its turn comes.
 */
export class InputBatch {
  private ops: InputOp[] = []
  private framed = false
  private queued = false

  constructor(
    private readonly deliver: (take: () => InputOp[]) => void,
    private readonly frame: (run: () => void) => void = nextFrame,
  ) {}

  /** Parts gathered and not taken yet. */
  get waiting(): readonly InputOp[] {
    return this.ops
  }

  text(text: string, replace = 0): void {
    if (!text && !replace) return
    const pieces = text ? textPieces(text) : ['']
    pieces.forEach((piece, i) => addOp(this.ops, i === 0 && replace ? { text: piece, replace } : { text: piece }))
    this.soon()
  }

  key(op: KeyOp): void {
    addOp(this.ops, op)
    this.soon()
  }

  /** Queues what has gathered now, ahead of a tap or a phone button that must come after it. */
  now(): void {
    if (this.queued || this.ops.length === 0) return
    this.queued = true
    this.deliver(() => this.take())
  }

  /** Drops what has gathered and not gone (control ended). */
  clear(): void {
    this.ops = []
  }

  private soon(): void {
    if (this.queued || this.framed) return
    this.framed = true
    this.frame(() => {
      this.framed = false
      this.now()
    })
  }

  private take(): InputOp[] {
    this.queued = false
    let text = 0
    let n = 0
    while (n < this.ops.length && n < MAX_OPS) {
      const op = this.ops[n]
      const size = 'text' in op ? op.text.length : 0
      if (n > 0 && text + size > MAX_SEND_TEXT) break
      text += size
      n++
    }
    const out = this.ops.slice(0, n)
    this.ops = this.ops.slice(n)
    if (this.ops.length) this.soon()
    return out
  }
}

/** What changed in the hidden field since what was sent: UTF-16 units taken back from the end, and text added after. */
export function fieldChange(sent: string, value: string): { replace: number; text: string } {
  const n = Math.min(sent.length, value.length)
  let same = 0
  while (same < n && sent.charCodeAt(same) === value.charCodeAt(same)) same++
  // A character's two halves go or stay together.
  if (same > 0 && isHigh(sent.charCodeAt(same - 1)) && (same < sent.length || same < value.length)) same--
  return { replace: sent.length - same, text: value.slice(same) }
}

/** The field holds no more than this; past it, only its last [KEEP] units stay. */
export const FIELD_MAX = 200
export const KEEP = 16

/**
 * The hidden field the keyboard types into, as the phone has it. The field
 * gets what the computer's input method makes (a composed word, an accent
 * held, a picked emoji); [change] says what to send for its new value. The
 * phone's cursor sits at the field's end, so after anything that moves it
 * (a key, a tap, a paste) the field starts again empty.
 */
export class FieldText {
  private sent = ''
  /** The input method is composing: nothing goes until it ends. */
  composing = false

  /** The text part for the field's new value, or null when there is nothing new or a composition is open. */
  change(value: string): TextOp | null {
    if (this.composing) return null
    const { replace, text } = fieldChange(this.sent, value)
    this.sent = value
    if (!replace && !text) return null
    return replace ? { text, replace: Math.min(replace, MAX_REPLACE) } : { text }
  }

  /** The phone's cursor moved: the field starts again empty. */
  reset(): void {
    this.sent = ''
  }

  /** A shorter value for a long field, keeping its end so an accent can still replace the letter before it; null to keep it. */
  keep(value: string): string | null {
    if (this.composing || value.length <= FIELD_MAX) return null
    let from = value.length - KEEP
    if (isHigh(value.charCodeAt(from - 1))) from--
    this.sent = value.slice(from)
    return this.sent
  }
}

/** One older request for a part (phones that don't list typing). */
export type LegacyStep = { t: 'control.text'; text: string } | { t: 'control.key'; key: ControlKey }

const LEGACY_KEYS = new Set<string>(['backspace', 'delete', 'enter', 'tab', 'left', 'right', 'up', 'down', 'home', 'end', 'select_all', 'copy', 'cut'])

/**
 * The parts as phones without typing take them: text as control.text, keys
 * one press at a time as control.key. Those phones can't select with Shift,
 * move by word, undo or redo, so such keys go plain or not at all, as before.
 */
export function legacySteps(ops: readonly InputOp[]): LegacyStep[] {
  const out: LegacyStep[] = []
  const push = (step: LegacyStep) => {
    const last = out[out.length - 1]
    if (step.t === 'control.text' && last?.t === 'control.text' && last.text.length + step.text.length <= MAX_TEXT) last.text += step.text
    else out.push(step)
  }
  for (const op of ops) {
    if ('text' in op) {
      for (let i = 0; i < (op.replace ?? 0); i++) push({ t: 'control.key', key: 'backspace' })
      if (op.text) push({ t: 'control.text', text: op.text })
      continue
    }
    if (op.by || !LEGACY_KEYS.has(op.key)) continue
    for (let i = 0; i < (op.count ?? 1); i++) push({ t: 'control.key', key: op.key as ControlKey })
  }
  return out
}
