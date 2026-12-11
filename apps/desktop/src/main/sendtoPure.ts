// The parts of "Send to phone" that need no Electron, so bun can test them:
// reading the command line, quoting for each file manager's menu file, the
// browser extension's message, and the queue that waits for a phone.

/** File managers start CalmOS with this, then the chosen files. */
export const SEND_FLAG = '--send-to-phone'

/** The longest text or link the browser extension may send, in characters. */
export const MAX_SEND_TEXT = 100_000

/**
 * The paths after [SEND_FLAG], or null when it is not there. Chromium moves its
 * own switches (and Electron's, like --allow-file-access-from-files) in among
 * them on a second instance, so anything starting with -- is dropped, and so is
 * anything in [ignore] (a dev run's app path).
 */
export function sendArgs(argv: readonly string[], ignore: readonly string[] = []): string[] | null {
  const at = argv.indexOf(SEND_FLAG)
  if (at < 0) return null
  return argv.slice(at + 1).filter((arg) => arg !== '' && !arg.startsWith('--') && !ignore.includes(arg))
}

/** One word for /bin/sh: single quotes, with each ' closed, escaped and reopened. */
export function shQuote(word: string): string {
  return `'${word.replace(/'/g, `'\\''`)}'`
}

/**
 * One argument of a desktop entry's Exec= (KDE service menus), as written in
 * the file: double quotes with " ` $ \ escaped, then the file's own string
 * escaping doubles every backslash, and % becomes %%.
 */
export function desktopExecArg(word: string): string {
  const quoted = `"${word.replace(/["`$\\]/g, (c) => `\\${c}`)}"`
  return quoted.replace(/\\/g, '\\\\').replace(/%/g, '%%')
}

/** A Nemo action's Exec= runs through a shell-like split after GKeyFile unescapes backslashes. */
export function nemoExecArg(word: string): string {
  return shQuote(word).replace(/\\/g, '\\\\')
}

/** Nautilus runs this with the selected files; it hands them to CalmOS. */
export function nautilusScript(command: readonly string[]): string {
  return `#!/bin/sh\nexec ${command.map(shQuote).join(' ')} ${SEND_FLAG} "$@"\n`
}

/** Dolphin and other KDE file managers: ~/.local/share/kio/servicemenus. */
export function kdeServiceMenu(command: readonly string[]): string {
  return [
    '[Desktop Entry]',
    'Type=Service',
    'MimeType=all/allfiles;',
    'Actions=send',
    'X-KDE-ServiceTypes=KonqPopupMenu/Plugin',
    '',
    '[Desktop Action send]',
    'Name=Send to phone',
    'Icon=phone',
    `Exec=${command.map(desktopExecArg).join(' ')} ${SEND_FLAG} %F`,
    '',
  ].join('\n')
}

/** Nemo (Cinnamon): ~/.local/share/nemo/actions. */
export function nemoAction(command: readonly string[]): string {
  return [
    '[Nemo Action]',
    'Name=Send to phone',
    'Comment=Send to your phone with CalmOS',
    `Exec=${command.map(nemoExecArg).join(' ')} ${SEND_FLAG} %F`,
    'Quote=double',
    'Selection=notnone',
    'Extensions=nodirs;',
    'Icon-Name=phone',
    '',
  ].join('\n')
}

/** `{ type: 'send', kind, value }` from the browser extension, or null for anything else (its pings). */
export function parseSendMessage(text: string): { kind: 'link' | 'text'; value: string } | null {
  if (text.length > MAX_SEND_TEXT + 1000) return null
  let message: unknown
  try {
    message = JSON.parse(text)
  } catch {
    return null
  }
  if (!message || typeof message !== 'object') return null
  const { type, kind, value } = message as Record<string, unknown>
  if (type !== 'send' || (kind !== 'link' && kind !== 'text')) return null
  if (typeof value !== 'string' || !value.trim() || value.length > MAX_SEND_TEXT) return null
  return { kind, value }
}

export const isWebLink = (text: string) => /^https?:\/\/\S+$/i.test(text.trim())

export type Outgoing = { kind: 'file'; path: string } | { kind: 'link' | 'text'; value: string }

export interface OutboxOptions {
  /** Sends what it can now and returns the rest, which waits for a phone. */
  send: (items: Outgoing[]) => Outgoing[]
  /** What was still waiting when the wait ran out. */
  giveUp: (items: Outgoing[]) => void
  /** How long things wait for a phone. */
  waitMs?: number
  /** Files opened one by one in quick succession go out as one batch. */
  gatherMs?: number
}

/** Things to send, held until a phone that can take them is connected. */
export class Outbox {
  private waiting: Outgoing[] = []
  private gather: ReturnType<typeof setTimeout> | null = null
  private wait: ReturnType<typeof setTimeout> | null = null

  constructor(private readonly options: OutboxOptions) {}

  get size(): number {
    return this.waiting.length
  }

  add(items: Outgoing[]) {
    if (!items.length) return
    this.waiting.push(...items)
    if (this.gather) clearTimeout(this.gather)
    this.gather = setTimeout(() => {
      this.gather = null
      this.flush()
    }, this.options.gatherMs ?? 300)
    this.wait ??= setTimeout(() => {
      this.wait = null
      if (this.gather) clearTimeout(this.gather)
      this.gather = null
      this.flush()
      const left = this.waiting
      this.waiting = []
      if (left.length) this.options.giveUp(left)
    }, this.options.waitMs ?? 20_000)
  }

  /** Try now; called after the gather pause and whenever a phone connects. */
  flush() {
    if (!this.waiting.length || this.gather) return
    const items = this.waiting
    this.waiting = []
    this.waiting = [...this.options.send(items), ...this.waiting]
    if (!this.waiting.length && this.wait) {
      clearTimeout(this.wait)
      this.wait = null
    }
  }
}
