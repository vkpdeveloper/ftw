// What CalmOS is doing with the phone's files for the person right now: a copy,
// a download, files going up. The main process keeps the list (main/worklist.ts);
// every page shows it in one pill above the dock (ui/WorkPill.tsx).

export type WorkKind = 'copy' | 'open' | 'drag' | 'save' | 'download' | 'upload' | 'send'

export interface FileWork {
  id: string
  kind: WorkKind
  /** The file's name, or the first one's. */
  name: string
  count: number
  /** 0 to 1. */
  progress: number
  state: 'running' | 'done' | 'failed' | 'stopped'
  /** With several, how many did not make it. */
  failed?: number
  /** Why it failed, in plain words. */
  reason?: string
  /** Something to say about work that did end well, in plain words. */
  note?: string
  /** Where it landed on this computer, to show in its folder. */
  path?: string
  /** The folder it goes to, as people read it: "Downloads", or a phone folder. */
  to?: string
}

const DOING: Record<WorkKind, string> = {
  copy: 'Copying',
  open: 'Opening',
  drag: 'Getting',
  save: 'Saving',
  download: 'Downloading',
  upload: 'Adding',
  send: 'Sending',
}

const DID: Record<WorkKind, string> = {
  copy: 'Copied',
  open: 'Opened',
  drag: 'Got',
  save: 'Saved',
  download: 'Saved',
  upload: 'Added',
  send: 'Sent',
}

const TO_DO: Record<WorkKind, string> = {
  copy: 'copy',
  open: 'open',
  drag: 'get',
  save: 'save',
  download: 'download',
  upload: 'add',
  send: 'send',
}

const what = (work: Pick<FileWork, 'name' | 'count'>, count = work.count) => (work.count === 1 ? work.name : `${count} ${count === 1 ? 'item' : 'items'}`)
const where = (work: FileWork) => (work.to && work.kind !== 'copy' ? ` to ${work.to}` : '')

/** The pill's words. The name can be long and is cut in the middle of the line, so it stands apart: [before] name [after]. */
export function workWords(work: FileWork): { before: string; name: string; after: string } {
  const failed = work.failed ?? 0
  switch (work.state) {
    case 'running':
      return { before: DOING[work.kind], name: what(work), after: where(work).trim() }
    case 'done':
      if (work.kind === 'copy') return { before: 'Copied', name: what(work), after: 'ready to paste' }
      if (work.kind === 'drag') return { before: '', name: what(work), after: work.count === 1 ? 'is ready to drag' : 'are ready to drag' }
      return { before: DID[work.kind], name: what(work), after: work.note ?? where(work).trim() }
    case 'failed':
      if (failed && failed < work.count) return { before: DID[work.kind], name: what(work, work.count - failed), after: `${failed} did not make it` }
      return { before: `Could not ${TO_DO[work.kind]}`, name: what(work), after: work.reason ?? '' }
    case 'stopped':
      return { before: `Stopped ${DOING[work.kind].toLowerCase()}`, name: what(work), after: '' }
  }
}

export const percent = (work: FileWork) => Math.floor(Math.max(0, Math.min(1, work.progress)) * 100)

/** The one the pill shows: what just ended, for as long as it stays listed, else the newest still running. */
export const shownWork = (list: readonly FileWork[]): FileWork | null => list.find((w) => w.state !== 'running') ?? list[0] ?? null

/** A banner's title and line for work that ended while the person was in another app; null when nothing is worth one. */
export function workNotice(work: FileWork): { title: string; body: string } | null {
  if (work.state === 'running' || work.state === 'stopped') return null
  if (work.state === 'done' && work.kind === 'open') return null
  const { before, name, after } = workWords(work)
  if (work.state === 'done' && work.kind === 'copy') return { title: `${before} ${name}`, body: 'Ready to paste' }
  if (work.state === 'done' && work.kind !== 'drag') return { title: `${before} ${name}`, body: work.note ?? (work.to ? `In ${work.to}` : '') }
  return { title: `${before} ${name}`.trim(), body: after }
}

/** What to call the button that shows a file in its folder. */
export const showLabel = (os: string) => (os === 'darwin' ? 'Show in Finder' : 'Show in folder')
