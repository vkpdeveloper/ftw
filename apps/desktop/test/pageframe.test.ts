import { describe, expect, test } from 'bun:test'
import { AnimatePresence, motion, PresenceContext } from 'motion/react'
import { createElement, useContext } from 'react'
import { renderToStaticMarkup } from 'react-dom/server'
import { PageBoundary, PageFrame } from '../src/renderer/ui/PageFrame'

/** Says whether the page's leave reaches it: what a list row with an exit sees. */
function Probe() {
  return createElement('span', null, useContext(PresenceContext) ? 'tied to the page switch' : 'free')
}

/** The window's page switch from App.tsx, with [content] as the page. */
const pageSwitch = (content: ReturnType<typeof createElement>) =>
  createElement(AnimatePresence, { mode: 'wait', initial: false }, createElement(motion.div, { key: 'history', exit: { opacity: 0 } }, content))

const fallback = () => createElement('p', null, 'This page hit a problem')

describe('page frame', () => {
  test("without the frame a page's rows wait on the page switch, which could leave the next page blank", () => {
    expect(renderToStaticMarkup(pageSwitch(createElement(Probe)))).toContain('tied to the page switch')
  })

  test("inside the frame a page's rows are free of the page switch", () => {
    const html = renderToStaticMarkup(pageSwitch(createElement(PageFrame, { fallback }, createElement(Probe))))
    expect(html).toContain('free')
    expect(html).not.toContain('tied to the page switch')
  })

  test('a page that renders fine shows as is', () => {
    const html = renderToStaticMarkup(createElement(PageFrame, { fallback }, createElement('h1', null, 'Calls')))
    expect(html).toBe('<h1>Calls</h1>')
  })

  test('a page that throws turns into the fallback, and Try again starts it over', () => {
    expect(PageBoundary.getDerivedStateFromError(new RangeError('Incorrect locale information provided'))).toEqual({ error: new RangeError('Incorrect locale information provided') })
    // A thrown undefined still counts as a problem, not as a page that rendered.
    expect(PageBoundary.getDerivedStateFromError(undefined).error).toBeInstanceOf(Error)
    const boundary = new PageBoundary({ fallback: (retry) => createElement('button', { onClick: retry }, 'Try again') })
    boundary.state = { error: new Error('boom'), tries: 0 }
    expect(renderToStaticMarkup(boundary.render() as never)).toBe('<button>Try again</button>')
    let next: unknown
    boundary.setState = ((update: (state: typeof boundary.state) => typeof boundary.state) => {
      next = update(boundary.state)
    }) as never
    boundary.retry()
    expect(next).toEqual({ error: null, tries: 1 })
  })

  test('a page that throws false, 0 or an empty string still turns into the fallback', () => {
    for (const thrown of [false, 0, '']) {
      const boundary = new PageBoundary({ fallback })
      boundary.state = { ...PageBoundary.getDerivedStateFromError(thrown), tries: 0 } as typeof boundary.state
      expect(renderToStaticMarkup(boundary.render() as never)).toBe('<p>This page hit a problem</p>')
    }
  })
})
