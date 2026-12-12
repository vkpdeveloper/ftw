import { describe, expect, test } from 'bun:test'
import {
  addOp,
  FIELD_MAX,
  fieldChange,
  FieldText,
  InputBatch,
  KEEP,
  legacySteps,
  MAX_COUNT,
  MAX_OPS,
  MAX_TEXT,
  repeats,
  textPieces,
  typingKey,
  type KeyPress,
} from '../src/renderer/lib/typing'
import type { InputOp } from '../src/shared/protocol'

const press = (key: string, mods: Partial<Omit<KeyPress, 'key'>> = {}): KeyPress => ({ key, ctrlKey: false, metaKey: false, altKey: false, shiftKey: false, ...mods })

describe('keys typed into the phone', () => {
  test('characters are text, named keys are keys, Escape is back', () => {
    for (const mac of [true, false]) {
      expect(typingKey(press('a'), mac)).toEqual({ kind: 'text', text: 'a' })
      expect(typingKey(press('A', { shiftKey: true }), mac)).toEqual({ kind: 'text', text: 'A' })
      expect(typingKey(press('😀'), mac)).toEqual({ kind: 'text', text: '😀' })
      expect(typingKey(press('Backspace'), mac)).toEqual({ kind: 'key', op: { key: 'backspace' } })
      expect(typingKey(press('Enter', { shiftKey: true }), mac)).toEqual({ kind: 'key', op: { key: 'enter', shift: true } })
      expect(typingKey(press('PageDown'), mac)).toEqual({ kind: 'key', op: { key: 'page_down' } })
      expect(typingKey(press('Escape'), mac)).toEqual({ kind: 'nav', action: 'back' })
      // Keys the input method composes with, and lone modifiers, stay the computer's.
      expect(typingKey(press('Dead'), mac)).toBeNull()
      expect(typingKey(press('Process'), mac)).toBeNull()
      expect(typingKey(press('Shift', { shiftKey: true }), mac)).toBeNull()
    }
  })

  test('Shift with a moving key selects', () => {
    expect(typingKey(press('ArrowLeft', { shiftKey: true }), false)).toEqual({ kind: 'key', op: { key: 'left', shift: true } })
    expect(typingKey(press('End', { shiftKey: true }), true)).toEqual({ kind: 'key', op: { key: 'end', shift: true } })
  })

  test('on a Mac, Command is the shortcut key and Option moves by word', () => {
    const cmd = { metaKey: true }
    expect(typingKey(press('a', cmd), true)).toEqual({ kind: 'key', op: { key: 'select_all' } })
    expect(typingKey(press('c', cmd), true)).toEqual({ kind: 'key', op: { key: 'copy' } })
    expect(typingKey(press('x', cmd), true)).toEqual({ kind: 'key', op: { key: 'cut' } })
    expect(typingKey(press('v', cmd), true)).toEqual({ kind: 'paste' })
    expect(typingKey(press('z', cmd), true)).toEqual({ kind: 'key', op: { key: 'undo' } })
    expect(typingKey(press('Z', { ...cmd, shiftKey: true }), true)).toEqual({ kind: 'key', op: { key: 'redo' } })
    expect(typingKey(press('ArrowLeft', cmd), true)).toEqual({ kind: 'key', op: { key: 'home' } })
    expect(typingKey(press('ArrowRight', { ...cmd, shiftKey: true }), true)).toEqual({ kind: 'key', op: { key: 'end', shift: true } })
    expect(typingKey(press('ArrowUp', cmd), true)).toEqual({ kind: 'key', op: { key: 'home', by: 'doc' } })
    expect(typingKey(press('ArrowDown', { ...cmd, shiftKey: true }), true)).toEqual({ kind: 'key', op: { key: 'end', shift: true, by: 'doc' } })
    expect(typingKey(press('Backspace', cmd), true)).toEqual({ kind: 'key', op: { key: 'backspace', by: 'line' } })
    expect(typingKey(press('ArrowLeft', { altKey: true }), true)).toEqual({ kind: 'key', op: { key: 'left', by: 'word' } })
    expect(typingKey(press('ArrowRight', { altKey: true, shiftKey: true }), true)).toEqual({ kind: 'key', op: { key: 'right', shift: true, by: 'word' } })
    expect(typingKey(press('Backspace', { altKey: true }), true)).toEqual({ kind: 'key', op: { key: 'backspace', by: 'word' } })
    // Option with a letter types a character (or starts an accent), so it is text or the input method's.
    expect(typingKey(press('∂', { altKey: true }), true)).toEqual({ kind: 'text', text: '∂' })
    // Ctrl is not the shortcut key on a Mac.
    expect(typingKey(press('a', { ctrlKey: true }), true)).toBeNull()
  })

  test('elsewhere, Ctrl is the shortcut key and moves by word', () => {
    const ctrl = { ctrlKey: true }
    expect(typingKey(press('a', ctrl), false)).toEqual({ kind: 'key', op: { key: 'select_all' } })
    expect(typingKey(press('v', ctrl), false)).toEqual({ kind: 'paste' })
    expect(typingKey(press('z', ctrl), false)).toEqual({ kind: 'key', op: { key: 'undo' } })
    expect(typingKey(press('y', ctrl), false)).toEqual({ kind: 'key', op: { key: 'redo' } })
    expect(typingKey(press('Z', { ...ctrl, shiftKey: true }), false)).toEqual({ kind: 'key', op: { key: 'redo' } })
    expect(typingKey(press('ArrowLeft', ctrl), false)).toEqual({ kind: 'key', op: { key: 'left', by: 'word' } })
    expect(typingKey(press('ArrowRight', { ...ctrl, shiftKey: true }), false)).toEqual({ kind: 'key', op: { key: 'right', shift: true, by: 'word' } })
    expect(typingKey(press('Delete', ctrl), false)).toEqual({ kind: 'key', op: { key: 'delete', by: 'word' } })
    expect(typingKey(press('Home', ctrl), false)).toEqual({ kind: 'key', op: { key: 'home', by: 'doc' } })
    // AltGr types characters; Alt alone and the Windows key are the computer's.
    expect(typingKey(press('@', { ctrlKey: true, altKey: true }), false)).toEqual({ kind: 'text', text: '@' })
    expect(typingKey(press('f', { altKey: true }), false)).toBeNull()
    expect(typingKey(press('ArrowLeft', { altKey: true }), false)).toBeNull()
    expect(typingKey(press('.', { metaKey: true }), false)).toBeNull()
  })

  test("the window's own shortcuts stay the window's", () => {
    for (const [mac, mod] of [
      [true, { metaKey: true }],
      [false, { ctrlKey: true }],
    ] as const) {
      expect(typingKey(press('s', mod), mac)).toBeNull()
      expect(typingKey(press('w', mod), mac)).toBeNull()
      expect(typingKey(press('q', mod), mac)).toBeNull()
      expect(typingKey(press('R', { ...mod, shiftKey: true }), mac)).toBeNull()
      expect(typingKey(press('A', { ...mod, shiftKey: true }), mac)).toBeNull()
      expect(typingKey(press('1', mod), mac)).toBeNull()
    }
    // The emoji picker on a Mac.
    expect(typingKey(press(' ', { metaKey: true, ctrlKey: true }), true)).toBeNull()
  })

  test('held keys repeat, except shortcuts done once and phone buttons', () => {
    expect(repeats({ kind: 'text', text: 'a' })).toBe(true)
    expect(repeats({ kind: 'key', op: { key: 'backspace' } })).toBe(true)
    expect(repeats({ kind: 'key', op: { key: 'undo' } })).toBe(true)
    expect(repeats({ kind: 'key', op: { key: 'copy' } })).toBe(false)
    expect(repeats({ kind: 'nav', action: 'back' })).toBe(false)
    expect(repeats({ kind: 'paste' })).toBe(false)
  })
})

describe('gathering what is typed', () => {
  test('text joins text, a held key counts up, and order is kept', () => {
    const ops: InputOp[] = []
    addOp(ops, { text: 'he' })
    addOp(ops, { text: 'llo' })
    addOp(ops, { key: 'backspace' })
    addOp(ops, { key: 'backspace' })
    addOp(ops, { key: 'left', shift: true })
    addOp(ops, { key: 'left' })
    addOp(ops, { text: '!' })
    expect(ops).toEqual([{ text: 'hello' }, { key: 'backspace', count: 2 }, { key: 'left', shift: true }, { key: 'left' }, { text: '!' }])
  })

  test('an accent that replaces a letter not sent yet replaces it here', () => {
    const ops: InputOp[] = []
    addOp(ops, { text: 'cafe' })
    addOp(ops, { text: 'é', replace: 1 })
    expect(ops).toEqual([{ text: 'café' }])
    // Taking back more than is waiting goes as its own part.
    addOp(ops, { text: 'x', replace: 9 })
    expect(ops).toEqual([{ text: 'café' }, { text: 'x', replace: 9 }])
  })

  test('copy is never counted up, and a count stops at its limit', () => {
    const ops: InputOp[] = []
    addOp(ops, { key: 'copy' })
    addOp(ops, { key: 'copy' })
    expect(ops).toEqual([{ key: 'copy' }, { key: 'copy' }])
    const held: InputOp[] = []
    for (let i = 0; i < MAX_COUNT + 3; i++) addOp(held, { key: 'right' })
    expect(held).toEqual([{ key: 'right', count: MAX_COUNT }, { key: 'right', count: 3 }])
  })

  test('long text goes in pieces that never split a character', () => {
    const text = 'a'.repeat(MAX_TEXT - 1) + '😀' + 'b'
    const pieces = textPieces(text)
    expect(pieces.join('')).toBe(text)
    expect(pieces[0]).toBe('a'.repeat(MAX_TEXT - 1))
    expect(pieces[1]).toBe('😀b')
  })

  test('one message a frame, and what comes while one is on its way joins the next', () => {
    const frames: (() => void)[] = []
    const sent: InputOp[][] = []
    const queued: (() => InputOp[])[] = []
    const batch = new InputBatch(
      (take) => queued.push(take),
      (run) => frames.push(run),
    )
    batch.text('h')
    batch.text('i')
    batch.key({ key: 'enter' })
    expect(frames.length).toBe(1)
    frames.shift()!()
    expect(queued.length).toBe(1)
    // More typing before the queued send's turn comes goes with it.
    batch.text('!')
    expect(frames.length).toBe(0)
    sent.push(queued.shift()!())
    expect(sent).toEqual([[{ text: 'hi' }, { key: 'enter' }, { text: '!' }]])
    batch.key({ key: 'backspace' })
    batch.key({ key: 'backspace' })
    frames.shift()!()
    sent.push(queued.shift()!())
    expect(sent[1]).toEqual([{ key: 'backspace', count: 2 }])
  })

  test('now sends ahead of a tap, and the frame after finds nothing left', () => {
    const frames: (() => void)[] = []
    const queued: (() => InputOp[])[] = []
    const batch = new InputBatch(
      (take) => queued.push(take),
      (run) => frames.push(run),
    )
    batch.text('x')
    batch.now()
    expect(queued.length).toBe(1)
    expect(queued.shift()!()).toEqual([{ text: 'x' }])
    frames.shift()!()
    expect(queued.length).toBe(0)
    batch.text('y')
    batch.clear()
    frames.shift()!()
    expect(queued.length).toBe(0)
  })

  test('a huge burst goes over several messages', () => {
    const frames: (() => void)[] = []
    const queued: (() => InputOp[])[] = []
    const batch = new InputBatch(
      (take) => queued.push(take),
      (run) => frames.push(run),
    )
    for (let i = 0; i < MAX_OPS + 10; i++) batch.key({ key: i % 2 ? 'left' : 'right' })
    frames.shift()!()
    expect(queued.shift()!().length).toBe(MAX_OPS)
    frames.shift()!()
    expect(queued.shift()!().length).toBe(10)
  })
})

describe('the hidden field and the input method', () => {
  test('a change is what was taken back from the end and what was added', () => {
    expect(fieldChange('', 'नमस्ते')).toEqual({ replace: 0, text: 'नमस्ते' })
    expect(fieldChange('cafe', 'café')).toEqual({ replace: 1, text: 'é' })
    expect(fieldChange('e', 'é')).toEqual({ replace: 0, text: '́' })
    expect(fieldChange('abc', 'abc')).toEqual({ replace: 0, text: '' })
    // An emoji's two halves go together.
    expect(fieldChange('😀', '😃')).toEqual({ replace: 2, text: '😃' })
  })

  test('text composed by an input method goes once, when the composition ends', () => {
    const field = new FieldText()
    field.composing = true
    expect(field.change('n')).toBeNull()
    expect(field.change('नम')).toBeNull()
    field.composing = false
    expect(field.change('नमस्ते')).toEqual({ text: 'नमस्ते' })
    expect(field.change('नमस्ते ')).toEqual({ text: ' ' })
  })

  test('an accent held down on a Mac replaces the letter typed before it', () => {
    const field = new FieldText()
    expect(field.change('e')).toEqual({ text: 'e' })
    expect(field.change('é')).toEqual({ text: 'é', replace: 1 })
  })

  test('a dead key and its letter go as the one character they make', () => {
    const field = new FieldText()
    field.composing = true
    expect(field.change('´')).toBeNull()
    field.composing = false
    expect(field.change('é')).toEqual({ text: 'é' })
  })

  test('after a reset the field starts again from empty', () => {
    const field = new FieldText()
    field.change('hello')
    field.reset()
    expect(field.change('x')).toEqual({ text: 'x' })
  })

  test('a long field keeps its end, and keeps sending only what is new', () => {
    const field = new FieldText()
    const long = 'a'.repeat(FIELD_MAX) + 'bc'
    field.change(long)
    const kept = field.keep(long)
    expect(kept).toBe(long.slice(-KEEP))
    expect(field.change(kept + 'd')).toEqual({ text: 'd' })
    expect(field.keep('short')).toBeNull()
  })
})

describe('phones without typing', () => {
  test('text and plain keys go one by one, as before', () => {
    expect(
      legacySteps([
        { text: 'cafe' },
        { text: 'é', replace: 1 },
        { key: 'backspace', count: 2 },
        { key: 'left', shift: true },
        { key: 'left', by: 'word' },
        { key: 'undo' },
        { key: 'copy' },
      ]),
    ).toEqual([
      { t: 'control.text', text: 'cafe' },
      { t: 'control.key', key: 'backspace' },
      { t: 'control.text', text: 'é' },
      { t: 'control.key', key: 'backspace' },
      { t: 'control.key', key: 'backspace' },
      { t: 'control.key', key: 'left' },
      { t: 'control.key', key: 'copy' },
    ])
  })
})
