import { describe, expect, test } from 'bun:test'
import { createElement } from 'react'
import { renderToStaticMarkup } from 'react-dom/server'
import ReactMarkdown from 'react-markdown'
import remarkGfm from 'remark-gfm'
import { markdownBlocks } from '../src/renderer/lib/markdownBlocks'
import { applyStreamEvents, batcher, type StreamEvent } from '../src/renderer/lib/streamItems'

const delta = (text: string, bubble?: boolean): StreamEvent => ({ type: 'delta', tag: 't', text, bubble })
const step = (stepId: string, label: string): StreamEvent => ({ type: 'step', tag: 't', stepId, step: { label } as never })

describe('streamed answer', () => {
  test('a batch applies exactly as the deltas one by one', () => {
    const events = [delta('Hel'), delta('lo'), step('s1', 'Searching'), delta('Found', true), step('s1', 'Searched'), delta(' it'), delta('Next', true)]
    const oneByOne = events.reduce((items, event) => applyStreamEvents(items, [event]), applyStreamEvents([], []))
    expect(applyStreamEvents([], events)).toEqual(oneByOne)
    expect(oneByOne).toEqual([
      { kind: 'text', text: 'Hello' },
      { kind: 'step', stepId: 's1', step: { label: 'Searched' } as never },
      { kind: 'text', text: 'Found it' },
      { kind: 'text', text: 'Next' },
    ])
  })

  test('pushes wait for the frame and arrive together, once', () => {
    const frames: (() => void)[] = []
    const got: number[][] = []
    const batch = batcher<number>(
      (items) => got.push(items),
      (run) => {
        frames.push(run)
        return () => frames.splice(frames.indexOf(run), 1)
      },
    )
    batch.push(1)
    batch.push(2)
    batch.push(3)
    expect(frames).toHaveLength(1)
    expect(got).toEqual([])
    frames.shift()!()
    expect(got).toEqual([[1, 2, 3]])
    batch.push(4)
    batch.clear()
    expect(frames).toHaveLength(0)
    batch.push(5)
    frames.shift()!()
    expect(got).toEqual([[1, 2, 3], [5]])
  })
})

const html = (text: string) => renderToStaticMarkup(createElement(ReactMarkdown, { remarkPlugins: [remarkGfm] }, text))
const parts = (text: string) => markdownBlocks(text).map(html).join('')
const flat = (markup: string) => markup.replace(/>\s+</g, '><').trim()

const SAMPLES = [
  'Plain answer.\n\nSecond paragraph with **bold** and `code`.\n\n# Heading\n\nText after.',
  '1. one\n\n2. two\n\n3. three\n\nAfter the list.',
  '- tight\n- list\n\nThen text\n\n- loose\n\n- list\n\n  continued in the item\n\nEnd.',
  'Code:\n\n```ts\nconst a = 1\n\nconst b = 2\n```\n\nAfter the code.\n\n~~~\nx\n\ny\n~~~',
  '| a | b |\n| - | - |\n| 1 | 2 |\n\n> quote\n\n> another\n\n---\n\nDone',
  'See [the docs][d].\n\nMore.\n\n[d]: https://example.com',
  'Text\n\n<div>\n\nhtml\n\n</div>\n\nEnd',
  'Para\n\n    indented code\n\n    more\n\nBack',
  'Title\n===\n\nBody\n\n+ plus item\n\n* star item\n\n2024. a year list?\n\nBye',
  'Unclosed fence:\n\n```\ncode\n\nstill code',
]

describe('streaming markdown parts', () => {
  test('parts render exactly as the whole', () => {
    for (const text of SAMPLES) {
      expect(markdownBlocks(text).join('')).toBe(text)
      expect(flat(parts(text))).toBe(flat(html(text)))
    }
  })

  test('also at every point while it streams in', () => {
    for (const text of SAMPLES) {
      for (let end = 1; end <= text.length; end++) {
        const prefix = text.slice(0, end)
        expect(flat(parts(prefix))).toBe(flat(html(prefix)))
      }
    }
  })

  test('splits ordinary answers, but not across fences or definitions', () => {
    expect(markdownBlocks(SAMPLES[0])).toHaveLength(4)
    expect(markdownBlocks(SAMPLES[3])).toEqual(['Code:\n\n', '```ts\nconst a = 1\n\nconst b = 2\n```\n\n', 'After the code.\n\n', '~~~\nx\n\ny\n~~~'])
    expect(markdownBlocks(SAMPLES[5])).toHaveLength(1)
  })
})
