import {
  AndroidIcon,
  ArrowDown01Icon,
  ArrowUp01Icon,
  File01Icon,
  Folder01Icon,
  GridViewIcon,
  Image01Icon,
  ListViewIcon,
  MusicNote01Icon,
  Pdf01Icon,
  PlayIcon,
  Txt01Icon,
  Video01Icon,
  Zip01Icon,
} from '@hugeicons/core-free-icons'
import type { IconSvgElement } from '@hugeicons/react'
import { memo, useEffect, useRef, useState, type ComponentProps, type DragEvent, type MouseEvent, type ReactNode } from 'react'
import { previewOf, thumbId } from '../../../shared/items'
import type { PhoneEntry } from '../../../shared/protocol'
import { useImageUrl } from '../../lib/calm'
import { bytesLabel } from '../../lib/format'
import { Icon } from '../../ui/kit'

const AUDIO = ['mp3', 'm4a', 'aac', 'ogg', 'opus', 'wav', 'flac', 'amr']
const ARCHIVE = ['zip', 'rar', '7z', 'tar', 'gz', 'tgz']

export function iconOf(entry: PhoneEntry): IconSvgElement {
  if (entry.dir) return Folder01Icon
  const ext = entry.name.split('.').pop()?.toLowerCase() ?? ''
  if (AUDIO.includes(ext)) return MusicNote01Icon
  if (ARCHIVE.includes(ext)) return Zip01Icon
  if (ext === 'apk') return AndroidIcon
  switch (previewOf(entry.name, entry.mime)) {
    case 'image':
      return Image01Icon
    case 'video':
      return Video01Icon
    case 'pdf':
      return Pdf01Icon
    case 'text':
      return Txt01Icon
    case 'none':
      return File01Icon
  }
}

const isVideo = (entry: PhoneEntry) => !entry.dir && !!entry.mime?.startsWith('video/')
/** Whether the phone can draw a small picture of it. */
export const pictured = (entry: PhoneEntry) => !entry.dir && !!entry.mime && /^(image|video)\//.test(entry.mime)

/** Name, then when, then how big. The header and every row share it, inside one scroller, so they always line up. */
export const COLUMNS = 'grid grid-cols-[minmax(0,1fr)_132px_76px] items-center gap-4 px-3 max-[620px]:grid-cols-[minmax(0,1fr)_76px]'

export interface Row {
  /** Its path, or its id in the Trash, where two can share a path. */
  key: string
  entry: PhoneEntry
  /** The folder it is in, when the list holds more than one folder's. */
  where?: string
  /** The middle column: when it changed, came or was deleted. */
  when: string
  /** Its part of the biggest one's size, drawn in the middle column instead. */
  share?: number
}

/** What a row or tile does, the same object for all of them and every render. */
export type RowDo = {
  click: (row: Row, e: MouseEvent) => void
  open: (row: Row) => void
  hover: (row: Row) => void
  dragStart: (row: Row, e: DragEvent) => void
  rename: (row: Row, name: string) => void
}

export interface CellProps {
  row: Row
  selected: boolean
  renaming: boolean
  /** A drag is over this folder. */
  aimed: boolean
  thumbs: boolean
  /** Takes drops: a folder in a place that shows folders. */
  drops: boolean
  on: RowDo
}

const cell = ({ row, renaming, drops, on }: CellProps) => ({
  'data-key': row.key,
  'data-drop': drops && row.entry.dir ? row.entry.path : undefined,
  role: 'option',
  draggable: !renaming,
  onClick: (e: MouseEvent) => on.click(row, e),
  onDoubleClick: () => on.open(row),
  onMouseEnter: () => on.hover(row),
  onDragStart: (e: DragEvent) => on.dragStart(row, e),
})

const AIMED = 'spring bg-ink/[0.14] outline-2 -outline-offset-2 outline-ink/60'

export const FileRow = memo(function FileRow(props: CellProps) {
  const { row, selected, renaming, aimed, thumbs, on } = props
  const { entry } = row
  return (
    <div
      {...cell(props)}
      aria-selected={selected}
      className={`file-row h-10 cursor-default rounded-[12px] text-[13.5px] ${COLUMNS} ${aimed ? AIMED : selected ? 'bg-ink/[0.12] liquid:bg-surface-strong liquid:glass-rim' : 'hover:bg-ink/[0.05]'}`}
    >
      <div className="flex min-w-0 items-center gap-3">
        <span className="grid h-7 w-7 shrink-0 place-items-center">
          <Thumb entry={entry} on={thumbs} className="h-7 w-7 rounded-[7px]" icon={20} />
        </span>
        {renaming ? (
          <RenameField name={entry.name} dir={entry.dir} onDone={(name) => on.rename(row, name)} />
        ) : (
          <span className="flex min-w-0 items-baseline gap-2.5">
            <span className="min-w-0 truncate" title={entry.name}>{entry.name}</span>
            {row.where ? <span className="min-w-0 shrink-[4] truncate text-[12px] text-muted">{row.where}</span> : null}
          </span>
        )}
      </div>
      {row.share === undefined ? (
        <span className="truncate text-[13px] text-muted max-[620px]:hidden">{row.when}</span>
      ) : (
        <span className="h-1.5 overflow-hidden rounded-full bg-ink/[0.08] max-[620px]:hidden">
          <span className="block h-full rounded-full bg-ink/60" style={{ width: `${Math.max(1, row.share * 100)}%` }} />
        </span>
      )}
      <span className="truncate text-right text-[13px] tabular-nums text-muted">{entry.dir && row.share === undefined ? '' : bytesLabel(entry.size)}</span>
    </div>
  )
})

export const FileTile = memo(function FileTile(props: CellProps) {
  const { row, selected, renaming, aimed, thumbs, on } = props
  const { entry } = row
  const picture = thumbs && pictured(entry)
  return (
    <div {...cell(props)} aria-selected={selected} title={entry.name} className="file-tile group min-w-0 cursor-default">
      <div
        className={`relative grid aspect-square place-items-center overflow-hidden rounded-[16px] ${aimed ? AIMED : selected ? 'bg-ink/[0.12]' : 'bg-ink/[0.05] group-hover:bg-ink/[0.08]'}`}
      >
        <Thumb entry={entry} on={thumbs} className="h-full w-full" icon={entry.dir ? 44 : 34} />
        {picture && isVideo(entry) ? (
          <span className="absolute bottom-2 left-2 grid h-6 w-6 place-items-center rounded-full bg-black/55 text-white">
            <Icon icon={PlayIcon} size={12} strokeWidth={2} />
          </span>
        ) : null}
        {/* Inside the tile, over the picture: tiles off screen skip painting, which cuts anything drawn outside them. */}
        {selected ? <span className="pointer-events-none absolute inset-0 rounded-[16px] shadow-[inset_0_0_0_2.5px_var(--ink),inset_0_0_0_4px_var(--bg)]" /> : null}
      </div>
      <div className="px-1 pt-2 text-center">
        {renaming ? (
          <RenameField name={entry.name} dir={entry.dir} onDone={(name) => on.rename(row, name)} />
        ) : (
          <TileName name={entry.name} />
        )}
        <div className="truncate pt-0.5 text-[11.5px] text-muted">{row.where ?? (entry.dir ? '' : bytesLabel(entry.size))}</div>
      </div>
    </div>
  )
})

/** One line, cut in the middle: the end of a photo's name is what tells it from the next. */
function TileName({ name }: { name: string }) {
  const cut = name.length > 14 ? name.length - 8 : name.length
  return (
    <div className="flex justify-center text-[12.5px] leading-snug">
      <span className="min-w-0 truncate">{name.slice(0, cut)}</span>
      <span className="shrink-0 whitespace-pre">{name.slice(cut)}</span>
    </div>
  )
}

/** List or grid. */
export function ViewSwitch({ view, onChange }: { view: 'list' | 'grid'; onChange: (view: 'list' | 'grid') => void }) {
  return (
    <div role="group" aria-label="View" className="flex h-10 items-center gap-0.5 rounded-full bg-surface p-1 liquid:glass">
      {(['list', 'grid'] as const).map((v) => (
        <button
          key={v}
          aria-label={v === 'list' ? 'List' : 'Grid'}
          title={v === 'list' ? 'List' : 'Grid'}
          aria-pressed={v === view}
          onClick={() => onChange(v)}
          className={`grid h-8 w-9 place-items-center rounded-full transition-colors ${v === view ? 'bg-surface-strong liquid:glass-rim' : 'text-ink/55 hover:text-ink'}`}
        >
          <Icon icon={v === 'list' ? ListViewIcon : GridViewIcon} size={17} />
        </button>
      ))}
    </div>
  )
}

/** The phone's small picture of a photo or video once it scrolls near; the file's icon until then and for the rest. */
function Thumb({ entry, on, className, icon }: { entry: PhoneEntry; on: boolean; className: string; icon: number }) {
  const picture = on && pictured(entry)
  const src = useImageUrl('file', picture ? thumbId(entry) : undefined)
  const [state, setState] = useState<{ src: string; ok: boolean } | null>(null)
  const loaded = state?.src === src ? state : null
  return (
    <>
      {src && loaded?.ok !== false ? (
        <img
          src={src}
          alt=""
          draggable={false}
          loading="lazy"
          decoding="async"
          onLoad={() => setState({ src, ok: true })}
          onError={() => setState({ src, ok: false })}
          className={`${className} col-start-1 row-start-1 object-cover ${loaded ? '' : 'opacity-0'}`}
        />
      ) : null}
      {loaded?.ok ? null : <Icon icon={iconOf(entry)} size={icon} strokeWidth={icon > 24 ? 1.2 : 1.5} className={`col-start-1 row-start-1 ${entry.dir ? 'text-ink/80' : 'text-ink/50'}`} />}
    </>
  )
}

/** Inline name field: Enter keeps, Esc or leaving it without a change keeps the old name. */
function RenameField({ name, dir, onDone }: { name: string; dir: boolean; onDone: (name: string) => void }) {
  const [value, setValue] = useState(name)
  const field = useRef<HTMLInputElement>(null)
  // Enter ends it and so does the blur that follows: only the first counts.
  const over = useRef(false)
  const done = (next: string) => {
    if (over.current) return
    over.current = true
    onDone(next)
  }
  useEffect(() => {
    const input = field.current
    if (!input) return
    input.focus()
    const dot = dir ? -1 : name.lastIndexOf('.')
    input.setSelectionRange(0, dot > 0 ? dot : name.length)
  }, [name, dir])
  return (
    <input
      ref={field}
      aria-label="Name"
      className="selectable -ml-2 w-full min-w-0 flex-1 rounded-[8px] bg-surface-strong px-2 py-1 text-[13.5px] outline-none"
      value={value}
      onChange={(e) => setValue(e.target.value)}
      onClick={(e) => e.stopPropagation()}
      onDoubleClick={(e) => e.stopPropagation()}
      onBlur={() => done(value)}
      onKeyDown={(e) => {
        if (e.key === 'Enter') done(value)
        if (e.key === 'Escape') {
          e.stopPropagation()
          done(name)
        }
      }}
    />
  )
}

export function SortHead({ label, active, desc, onClick, className = '' }: { label: string; active: boolean; desc: boolean; onClick: () => void; className?: string }) {
  return (
    <button aria-label={`Sort by ${label.toLowerCase()}`} className={`flex items-center gap-1 ${active ? 'text-ink/80' : 'hover:text-ink/80'} ${className}`} onClick={onClick}>
      {label}
      {active ? <Icon icon={desc ? ArrowDown01Icon : ArrowUp01Icon} size={13} /> : null}
    </button>
  )
}

export interface SideItemProps {
  icon: IconSvgElement
  label: string
  /** The folder it is in, to tell two of one name apart. */
  inside?: string
  title?: string
  active: boolean
  aimed?: boolean
  drop?: string
  onClick: () => void
}

/** Takes what else a menu around it needs, such as its right click. */
export function SideItem({ icon, label, inside, title, active, aimed = false, drop, onClick, ...rest }: SideItemProps & Omit<ComponentProps<'button'>, keyof SideItemProps>) {
  return (
    <button
      {...rest}
      title={title}
      data-drop={drop}
      aria-current={active ? 'page' : undefined}
      className={`flex h-9 w-full items-center gap-3 rounded-[12px] px-3 text-left text-[13.5px] transition-colors ${
        aimed ? AIMED : active ? 'bg-ink/[0.1] text-ink liquid:bg-surface-strong liquid:glass-rim' : 'text-ink/65 hover:bg-ink/[0.05] hover:text-ink'
      }`}
      onClick={onClick}
    >
      <Icon icon={icon} size={18} className="shrink-0" />
      <span className="truncate">{label}</span>
      {inside ? <span className="min-w-0 shrink-[4] truncate text-[12px] text-muted">{inside}</span> : null}
    </button>
  )
}

/** One action of the strip under the list, named on a wide window. */
export function FootButton({ icon, label, onClick }: { icon: IconSvgElement; label: string; onClick: () => void }) {
  return (
    <button aria-label={label} title={label} onClick={onClick} className="flex h-8 shrink-0 items-center gap-2 rounded-full px-3 text-[13px] text-ink/80 transition-colors hover:bg-ink/[0.08] hover:text-ink">
      <Icon icon={icon} size={16} />
      <span className="max-[1080px]:hidden">{label}</span>
    </button>
  )
}

export function SectionLabel({ children }: { children: ReactNode }) {
  return <div className="px-3 pb-1.5 pt-4 text-[12px] text-muted first:pt-2">{children}</div>
}
