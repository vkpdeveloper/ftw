import { memo } from 'react'
import ReactMarkdown, { type Components } from 'react-markdown'
import remarkGfm from 'remark-gfm'
import { calm } from '../lib/calm'
import { markdownBlocks } from '../lib/markdownBlocks'

const components: Components = {
  // Links open in the browser, never inside the app window.
  a: ({ href, children }) => (
    <a
      href={href}
      onClick={(e) => {
        e.preventDefault()
        if (href && /^https?:/i.test(href)) void calm.invoke('openExternal', href)
      }}
    >
      {children}
    </a>
  ),
  table: ({ children }) => (
    <div className="md-table">
      <table>{children}</table>
    </div>
  ),
}

/**
 * Answer text as the phone's chat renders it: CommonMark plus tables, styled by `.md` in styles.css.
 * While [streaming], finished blocks keep their parse and only the last one is parsed again.
 */
export const Markdown = memo(function Markdown({ text, className = '', streaming = false }: { text: string; className?: string; streaming?: boolean }) {
  return (
    <div className={`md selectable ${className}`}>
      {streaming ? (
        markdownBlocks(text).map((block, i) => <Block key={i} text={block} />)
      ) : (
        <ReactMarkdown remarkPlugins={[remarkGfm]} components={components}>
          {text}
        </ReactMarkdown>
      )}
    </div>
  )
})

const Block = memo(function Block({ text }: { text: string }) {
  return (
    <ReactMarkdown remarkPlugins={[remarkGfm]} components={components}>
      {text}
    </ReactMarkdown>
  )
})
