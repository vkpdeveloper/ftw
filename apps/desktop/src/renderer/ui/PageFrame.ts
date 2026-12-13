import { PresenceContext } from 'motion/react'
import { Component, createElement, type ErrorInfo, type ReactNode } from 'react'

/**
 * What a page sits in inside the window's page switch. Plain createElement,
 * so tests can render it without a DOM.
 *
 * The switch (App.tsx) waits for the leaving page to finish its exit before
 * it mounts the next one. Left alone, motion hands that wait to every motion
 * element in the page with an exit, such as each list row (Rise): leaving a
 * long list then collapsed every row to no height, and a row that mounted
 * during the exit (History loading more as its rows collapsed into view)
 * never ran its exit, so the wait never ended and the next page stayed blank.
 * Cutting presence here leaves only the page's own fade for the switch to
 * wait on. Lists inside a page keep their own AnimatePresence as before.
 */
export function PageFrame({ children, fallback }: { children?: ReactNode; fallback: (retry: () => void) => ReactNode }) {
  return createElement(PresenceContext.Provider, { value: null }, createElement(PageBoundary, { fallback }, children))
}

type BoundaryProps = { children?: ReactNode; fallback: (retry: () => void) => ReactNode }
type BoundaryState = { error: unknown; tries: number }

/** A page that throws shows [fallback] in its place instead of taking the window down with it. */
export class PageBoundary extends Component<BoundaryProps, BoundaryState> {
  override state: BoundaryState = { error: null, tries: 0 }

  static getDerivedStateFromError(error: unknown): Partial<BoundaryState> {
    return { error: error ?? new Error('Unknown page error') }
  }

  override componentDidCatch(error: unknown, info: ErrorInfo) {
    console.error('A page hit a problem', error, info.componentStack)
  }

  /** Mounts the page afresh. */
  retry = () => this.setState((state) => ({ error: null, tries: state.tries + 1 }))

  override render() {
    if (this.state.error !== null) return this.props.fallback(this.retry)
    // A new key on Try again, so the page starts over rather than reusing what threw.
    return createElement(Fresh, { key: this.state.tries }, this.props.children)
  }
}

function Fresh({ children }: { children?: ReactNode }) {
  return children
}
