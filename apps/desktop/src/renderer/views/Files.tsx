import {
  AndroidIcon,
  ArrowDown01Icon,
  ArrowRight01Icon,
  ArrowUp01Icon,
  Delete02Icon,
  Download04Icon,
  File01Icon,
  Folder01Icon,
  FolderAddIcon,
  Image01Icon,
  MusicNote01Icon,
  Pdf01Icon,
  PencilEdit02Icon,
  SdCardIcon,
  Search01Icon,
  SmartPhone01Icon,
  Txt01Icon,
  Video01Icon,
  Zip01Icon,
} from '@hugeicons/core-free-icons'
import type { IconSvgElement } from '@hugeicons/react'
import { AnimatePresence } from 'motion/react'
import { memo, useEffect, useMemo, useRef, useState, type DragEvent, type MouseEvent } from 'react'
import type { PhoneItem } from '../../shared/bridge'
import { previewOf } from '../../shared/items'
import type { PhoneEntry, StorageRoot } from '../../shared/protocol'
import { calm, request, RequestError, useHasFeature, useRequest, useSnapshotPart, type Load } from '../lib/calm'
import { bytesLabel, shortDate } from '../lib/format'
import { ContextMenu, ContextMenuContent, ContextMenuItem, ContextMenuSeparator, ContextMenuTrigger } from '../ui/ContextMenu'
import { OpenWithMenu, useCanCopyFiles, useItemActions } from '../ui/ItemMenu'
import { AwayNote, Empty, Icon, Pill, PillField, RoundButton, Sheet, Skeleton, SolidButton, GhostButton, useToast } from '../ui/kit'
import { Viewer, type ViewerEntry } from '../ui/Viewer'

type SortKey = 'name' | 'modified' | 'size'
type Listing = { path: string; entries: PhoneEntry[] }

/** Files small enough to fetch on hover, so a drag can start right away. */
const PREFETCH_MAX = 64 * 1024 * 1024
const QUICK = ['Download', 'DCIM', 'Documents', 'Pictures']
const AUDIO = ['mp3', 'm4a', 'aac', 'ogg', 'opus', 'wav', 'flac', 'amr']
const ARCHIVE = ['zip', 'rar', '7z', 'tar', 'gz', 'tgz']

const fileItem = (entry: PhoneEntry): PhoneItem => ({ kind: 'file', ...entry })
const errorText = (error: unknown) => (error instanceof RequestError ? error.message : 'Could not do that')

function iconOf(entry: PhoneEntry): IconSvgElement {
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

const dateLabel = (time: number) => (time ? shortDate(time) : '')

/** "New folder", then "New folder 2" and so on. */
function freeFolderName(entries: PhoneEntry[]): string {
  const taken = new Set(entries.map((e) => e.name.toLowerCase()))
  let name = 'New folder'
  for (let i = 2; taken.has(name.toLowerCase()); i++) name = `New folder ${i}`
  return name
}

export function Files() {
  const connected = useSnapshotPart((s) => !!s.phone?.connected)
  const has = useHasFeature('phonefiles')
  // Asked even while Phone files is off: a build without it answers unsupported, so the page doesn't point at a switch that isn't there.
  const [roots, reload] = useRequest('files.roots', connected ? {} : null)
  useEffect(() => {
    if (has) reload()
  }, [has, reload])
  if (!connected) return <Shell><AwayNote /></Shell>
  if (roots.state === 'error' && roots.code === 'unsupported') {
    return <Shell><Empty title="This phone does not share files" body="This version of CalmOS on the phone leaves phone files out. The full version shares them once you turn on Settings > Computers > Phone files." /></Shell>
  }
  if (!has) return <Shell><Empty title="Turn on Phone files on your phone" body="On your phone, open Settings > Computers > Phone files." /></Shell>
  if (roots.state === 'error') return <Shell><Empty title={roots.code === 'denied' ? 'Turn on Phone files on your phone' : 'Could not open phone files'} body={roots.message} /></Shell>
  if (roots.state === 'loading') return <Shell><Skeleton count={8} /></Shell>
  return <Browser roots={roots.data.roots} />
}

function Shell({ children }: { children?: React.ReactNode }) {
  return (
    <div className="h-full px-6 pt-2">
      <h1 className="display pb-3 pt-1 text-[30px] leading-tight">Phone files</h1>
      {children}
    </div>
  )
}

/** The folder's listing; while a folder with nothing cached loads, the last listing stays up, dimmed. */
function useListing(path: string) {
  const [load, reload] = useRequest('files.list', { path })
  const last = useRef<Load<Listing>>(load)
  const stale = load.state === 'loading'
  if (!stale) last.current = load
  return { load: stale ? last.current : load, stale, reload }
}

function Browser({ roots }: { roots: StorageRoot[] }) {
  const toast = useToast()
  const [path, setPath] = useState(roots[0]?.path ?? '/storage/emulated/0')
  const { load, stale, reload } = useListing(path)
  const [filter, setFilter] = useState('')
  const [sort, setSort] = useState<{ key: SortKey; desc: boolean }>({ key: 'name', desc: false })
  const [selected, setSelected] = useState<Set<string>>(new Set())
  const anchor = useRef<string | null>(null)
  const [renaming, setRenaming] = useState<string | null>(null)
  const [confirm, setConfirm] = useState<PhoneEntry[] | null>(null)
  const [viewing, setViewing] = useState<number | null>(null)
  const [dropping, setDropping] = useState(false)
  const [ready, setReady] = useState<Set<string>>(new Set())
  const [menuFor, setMenuFor] = useState<PhoneEntry | null>(null)
  const renameAfterMenu = useRef<string | null>(null)
  const actions = useItemActions()
  const canCopyFiles = useCanCopyFiles()

  const root = roots.find((r) => path === r.path || path.startsWith(`${r.path}/`)) ?? roots[0]
  const crumbs = useMemo(() => {
    const rest = root && path.length > root.path.length ? path.slice(root.path.length + 1).split('/') : []
    const out = [{ name: root?.name ?? 'Phone', path: root?.path ?? path }]
    for (const part of rest) out.push({ name: part, path: `${out[out.length - 1].path}/${part}` })
    return out
  }, [path, root])

  const all = load.state === 'ready' ? load.data.entries : []
  const shown = useMemo(() => {
    const needle = filter.trim().toLowerCase()
    const list = all.filter((e) => !e.name.startsWith('.') && (!needle || e.name.toLowerCase().includes(needle)))
    const dir = sort.desc ? -1 : 1
    return list.sort((a, b) => {
      if (a.dir !== b.dir) return a.dir ? -1 : 1
      const by =
        sort.key === 'name'
          ? a.name.localeCompare(b.name, undefined, { numeric: true, sensitivity: 'base' })
          : sort.key === 'size'
            ? a.size - b.size
            : a.modified - b.modified
      return by * dir || a.name.localeCompare(b.name)
    })
  }, [all, filter, sort])
  const picked = shown.filter((e) => selected.has(e.path))
  const viewable = useMemo(() => shown.filter((e) => !e.dir), [shown])
  const viewerEntries = useMemo<ViewerEntry[]>(
    () =>
      viewable.map((e) => ({
        key: e.path,
        item: fileItem(e),
        preview: previewOf(e.name, e.mime),
        detail: `${dateLabel(e.modified)}, ${bytesLabel(e.size)}`,
      })),
    [viewable],
  )

  const go = (next: string) => {
    setPath(next)
    setSelected(new Set())
    setFilter('')
    setRenaming(null)
    anchor.current = null
  }

  const open = (entry: PhoneEntry) => {
    if (entry.dir) return go(entry.path)
    setViewing(viewable.findIndex((e) => e.path === entry.path))
  }

  const click = (entry: PhoneEntry, e: MouseEvent) => {
    if (e.shiftKey && anchor.current) {
      const from = shown.findIndex((x) => x.path === anchor.current)
      const to = shown.findIndex((x) => x.path === entry.path)
      const [a, b] = from < to ? [from, to] : [to, from]
      setSelected(new Set(shown.slice(a, b + 1).map((x) => x.path)))
      return
    }
    anchor.current = entry.path
    if (e.metaKey || e.ctrlKey) {
      setSelected((s) => {
        const next = new Set(s)
        if (next.has(entry.path)) next.delete(entry.path)
        else next.add(entry.path)
        return next
      })
    } else setSelected(new Set([entry.path]))
  }

  const prefetch = (entry: PhoneEntry) => {
    if (entry.dir || entry.size > PREFETCH_MAX || ready.has(entry.path)) return
    void calm.invoke('itemPrefetch', fileItem(entry)).then((ok) => ok && setReady((s) => new Set(s).add(entry.path)))
  }

  const dragOut = (entry: PhoneEntry, e: DragEvent) => {
    e.preventDefault()
    const files = (selected.has(entry.path) ? picked : [entry]).filter((x) => !x.dir)
    if (!files.length) return toast('Use Download for folders')
    if (files.some((x) => x.size > PREFETCH_MAX)) return toast('Use Download for files this big')
    void calm.invoke('itemDrag', files.map(fileItem)).then((dragged) => {
      if (!dragged) toast('Getting the file, try again in a moment')
    })
  }

  const download = async (entries: PhoneEntry[]) => {
    if (!entries.length) return
    toast(entries.length === 1 ? `Downloading ${entries[0].name}` : `Downloading ${entries.length} items`)
    const saved = await calm.invoke('filesDownload', entries)
    if (saved < entries.length) toast(saved ? `${entries.length - saved} did not download` : 'Could not download that')
  }

  const upload = async (paths: string[]) => {
    if (!paths.length) return
    const folder = path
    toast(paths.length === 1 ? 'Adding 1 item' : `Adding ${paths.length} items`)
    const sent = await calm.invoke('filesUpload', folder, paths)
    toast(sent === paths.length ? 'Added to the phone' : `${paths.length - sent} did not arrive`)
    reload()
  }

  const newFolder = async () => {
    try {
      const { entry } = await request('files.mkdir', { path, name: freeFolderName(all) })
      reload()
      setSelected(new Set([entry.path]))
      setRenaming(entry.path)
    } catch (error) {
      toast(errorText(error))
    }
  }

  const rename = async (entry: PhoneEntry, name: string) => {
    setRenaming(null)
    if (!name.trim() || name === entry.name) return
    try {
      const reply = await request('files.rename', { path: entry.path, name: name.trim() })
      setSelected(new Set([reply.entry.path]))
      reload()
    } catch (error) {
      toast(errorText(error))
    }
  }

  const remove = async (entries: PhoneEntry[]) => {
    setConfirm(null)
    try {
      const { deleted } = await request('files.delete', { paths: entries.map((e) => e.path) })
      toast(deleted === 1 ? 'Deleted 1 item' : `Deleted ${deleted} items`)
    } catch (error) {
      toast(errorText(error))
    }
    setSelected(new Set())
    reload()
  }

  // Keys work while nothing else (a field, the viewer, a sheet) has them.
  useEffect(() => {
    if (viewing !== null || confirm || renaming) return
    const onKey = (e: KeyboardEvent) => {
      const target = e.target as HTMLElement | null
      if (target?.closest('input, textarea, [role="menu"]')) return
      const mod = e.metaKey || e.ctrlKey
      if (mod && e.key === 'ArrowUp') {
        e.preventDefault()
        if (crumbs.length > 1) go(crumbs[crumbs.length - 2].path)
      } else if (mod && e.key.toLowerCase() === 'a') {
        e.preventDefault()
        setSelected(new Set(shown.map((x) => x.path)))
      } else if (e.key === 'Escape') {
        setSelected(new Set())
      } else if ((e.key === 'Enter' || e.key === ' ') && picked.length === 1) {
        e.preventDefault()
        open(picked[0])
      } else if ((e.key === 'Delete' || (mod && e.key === 'Backspace')) && picked.length) {
        e.preventDefault()
        setConfirm(picked)
      } else if (e.key === 'ArrowDown' || e.key === 'ArrowUp') {
        e.preventDefault()
        const at = shown.findIndex((x) => x.path === anchor.current)
        const next = shown[Math.min(shown.length - 1, Math.max(0, at + (e.key === 'ArrowDown' ? 1 : -1)))]
        if (!next) return
        anchor.current = next.path
        setSelected(new Set([next.path]))
        document.getElementById(`row-${next.path}`)?.scrollIntoView({ block: 'nearest' })
      }
    }
    window.addEventListener('keydown', onKey)
    return () => window.removeEventListener('keydown', onKey)
  })

  const onDrop = (e: DragEvent) => {
    e.preventDefault()
    e.stopPropagation()
    setDropping(false)
    const paths = [...e.dataTransfer.files].map((f) => calm.pathForFile(f)).filter(Boolean)
    void upload(paths)
  }

  // Right-click acts on the selection when the row is in it, like Finder; otherwise it selects just that row.
  const onContextMenu = (e: MouseEvent) => {
    const row = (e.target as HTMLElement).closest<HTMLElement>('[data-path]')
    const entry = row && !renaming ? shown.find((x) => x.path === row.dataset.path) : undefined
    if (!entry) return e.preventDefault()
    if (!selected.has(entry.path)) {
      anchor.current = entry.path
      setSelected(new Set([entry.path]))
    }
    setMenuFor(entry)
  }
  const targets = menuFor ? (selected.has(menuFor.path) ? picked : [menuFor]) : []
  const targetFiles = targets.filter((x) => !x.dir)
  const allFiles = targets.length > 0 && targetFiles.length === targets.length

  // Rows get handlers that never change and call the newest closures, so a memoised row renders again only when its own entry or marks do.
  const latest = useRef({ click, open, prefetch, dragOut, rename })
  latest.current = { click, open, prefetch, dragOut, rename }
  const rowDo = useMemo<RowDo>(
    () => ({
      click: (entry, e) => latest.current.click(entry, e),
      open: (entry) => latest.current.open(entry),
      hover: (entry) => latest.current.prefetch(entry),
      dragStart: (entry, e) => latest.current.dragOut(entry, e),
      rename: (entry, name) => void latest.current.rename(entry, name),
    }),
    [],
  )

  const sortBy = (key: SortKey) => setSort((s) => (s.key === key ? { key, desc: !s.desc } : { key, desc: key !== 'name' }))

  return (
    <div className="flex h-full gap-6 px-6 pt-2">
      <aside className="w-48 shrink-0 pb-32 max-[880px]:hidden">
        {/* In Liquid glass the places float on a glass sidebar, like Finder's. */}
        <div className="pt-[62px] liquid:mt-[54px] liquid:rounded-[22px] liquid:p-2 liquid:pt-2 liquid:glass">
          {roots.map((r) => (
            <div key={r.path} className="pb-3 liquid:last:pb-0">
              <SideItem icon={r.path === roots[0].path ? SmartPhone01Icon : SdCardIcon} label={r.name} active={path === r.path} onClick={() => go(r.path)} />
              <div className="px-3 pb-1 text-[11.5px] text-ink/40">{bytesLabel(r.free)} free of {bytesLabel(r.total)}</div>
              {r.path === roots[0].path
                ? QUICK.map((name) => (
                    <SideItem key={name} icon={Folder01Icon} label={name} active={path === `${r.path}/${name}`} onClick={() => go(`${r.path}/${name}`)} />
                  ))
                : null}
            </div>
          ))}
        </div>
      </aside>

      <section
        className={`relative flex min-w-0 flex-1 flex-col rounded-[20px] transition-colors ${dropping ? 'bg-ink/[0.05]' : ''}`}
        onDragOver={(e) => {
          if (![...e.dataTransfer.types].includes('Files')) return
          e.preventDefault()
          e.stopPropagation()
          setDropping(true)
        }}
        onDragLeave={(e) => {
          if (!e.currentTarget.contains(e.relatedTarget as Node | null)) setDropping(false)
        }}
        onDrop={onDrop}
      >
        <div className="flex items-end justify-between gap-4 pb-2 pt-1">
          <h1 className="display truncate text-[30px] leading-tight">Phone files</h1>
          <div className="flex items-center gap-2">
            <div className="w-56">
              <PillField value={filter} onChange={setFilter} placeholder="Filter this folder" icon={Search01Icon} />
            </div>
            <RoundButton icon={FolderAddIcon} label="New folder" size={44} onClick={() => void newFolder()} />
          </div>
        </div>

        {/* Narrow windows hide the side list; its places stay reachable as pills. */}
        <div className="hidden gap-2 overflow-x-auto pb-2 max-[880px]:flex [&>*]:shrink-0">
          {places(roots).map((place) => (
            <Pill key={place.path} active={path === place.path} onClick={() => go(place.path)}>
              {place.label}
            </Pill>
          ))}
        </div>

        <div className="flex min-h-10 items-center gap-2">
          <nav className="flex min-w-0 flex-1 items-center gap-0.5 text-[13.5px] liquid:h-9 liquid:flex-initial liquid:rounded-full liquid:px-1 liquid:glass" aria-label="Folder path">
            {crumbs.map((c, i) => (
              <span key={c.path} className="flex min-w-0 items-center gap-0.5">
                {i > 0 ? <Icon icon={ArrowRight01Icon} size={14} className="shrink-0 text-ink/35" /> : null}
                <button
                  className={`truncate rounded-full px-2 py-1 hover:bg-ink/[0.07] liquid:hover:bg-surface-strong ${i === crumbs.length - 1 ? 'text-ink' : 'text-ink/55'}`}
                  onClick={() => go(c.path)}
                >
                  {c.name}
                </button>
              </span>
            ))}
          </nav>
          {picked.length ? (
            <div className="flex shrink-0 items-center gap-1.5">
              <span className="pr-1 text-[12.5px] text-ink/50">{picked.length} selected</span>
              <RoundButton icon={Download04Icon} label="Download" size={36} onClick={() => void download(picked)} />
              {picked.length === 1 ? <RoundButton icon={PencilEdit02Icon} label="Rename" size={36} onClick={() => setRenaming(picked[0].path)} /> : null}
              <RoundButton icon={Delete02Icon} label="Delete" size={36} onClick={() => setConfirm(picked)} />
            </div>
          ) : null}
        </div>

        <div className="grid grid-cols-[minmax(0,1fr)_180px_90px] gap-3 border-b border-ink/[0.07] px-3 pb-1.5 pt-2 text-[12px] text-ink/45">
          <SortHead label="Name" active={sort.key === 'name'} desc={sort.desc} onClick={() => sortBy('name')} />
          <SortHead label="Date modified" active={sort.key === 'modified'} desc={sort.desc} onClick={() => sortBy('modified')} />
          <SortHead label="Size" active={sort.key === 'size'} desc={sort.desc} onClick={() => sortBy('size')} right />
        </div>

        <ContextMenu>
          <ContextMenuTrigger asChild onContextMenu={onContextMenu}>
            <div className={`scroll min-h-0 flex-1 pb-32 transition-opacity ${stale ? 'opacity-50' : ''}`} onClick={(e) => e.target === e.currentTarget && setSelected(new Set())}>
              {load.state === 'loading' ? <Skeleton count={8} /> : null}
              {load.state === 'error' && !stale ? (
                <Empty title={load.code === 'not_found' ? 'This folder is gone' : 'Could not open this folder'} body={load.message} action={<Pill onClick={() => go(roots[0].path)}>Go to {roots[0].name}</Pill>} />
              ) : null}
              {load.state === 'ready' && !stale && !shown.length ? (
                filter.trim() ? <Empty title="No matches" /> : <Empty title="This folder is empty" body="Drop files here to add them." />
              ) : null}
              {shown.map((entry) => (
                <FileRow key={entry.path} entry={entry} selected={selected.has(entry.path)} renaming={renaming === entry.path} on={rowDo} />
              ))}
            </div>
          </ContextMenuTrigger>
          {/* Rename starts once the menu has closed and let go of focus, or its field would lose it at once. */}
          <ContextMenuContent
            onCloseAutoFocus={(e) => {
              e.preventDefault()
              setRenaming(renameAfterMenu.current)
              renameAfterMenu.current = null
            }}
          >
            {targets.length === 1 && targets[0].dir ? <ContextMenuItem onSelect={() => go(targets[0].path)}>Open</ContextMenuItem> : null}
            {allFiles ? <ContextMenuItem onSelect={() => void actions.open(targetFiles.map(fileItem))}>Open on computer</ContextMenuItem> : null}
            {allFiles && targets.length === 1 ? <OpenWithMenu item={fileItem(targets[0])} /> : null}
            {allFiles || (targets.length === 1 && targets[0].dir) ? <ContextMenuSeparator /> : null}
            <ContextMenuItem onSelect={() => void download(targets)}>{targets.length > 1 ? `Download ${targets.length} items` : 'Download'}</ContextMenuItem>
            {allFiles && canCopyFiles ? (
              <ContextMenuItem onSelect={() => void actions.copyFiles(targetFiles.map(fileItem))}>{targets.length > 1 ? `Copy ${targets.length} files` : 'Copy'}</ContextMenuItem>
            ) : null}
            {targets.length === 1 ? <ContextMenuItem onSelect={() => (renameAfterMenu.current = targets[0].path)}>Rename</ContextMenuItem> : null}
            <ContextMenuSeparator />
            <ContextMenuItem onSelect={() => setConfirm(targets)}>{targets.length > 1 ? `Delete ${targets.length} items` : 'Delete'}</ContextMenuItem>
          </ContextMenuContent>
        </ContextMenu>

        <TransferPill />

        {dropping ? (
          <div className="pointer-events-none absolute inset-0 grid place-items-center rounded-[20px] border-2 border-dashed border-ink/40">
            <div className="display rounded-full bg-bg px-5 py-2 text-[22px] liquid:glass-panel">Drop to add to {crumbs[crumbs.length - 1].name}</div>
          </div>
        ) : null}
      </section>


      <AnimatePresence>
        {viewing !== null && viewerEntries[viewing] ? (
          <Viewer entries={viewerEntries} index={viewing} onIndex={setViewing} onClose={() => setViewing(null)} onDelete={(i) => setConfirm([viewable[i]])} />
        ) : null}
      </AnimatePresence>

      {/* After the viewer, so deleting from it asks on top of it. */}
      <Sheet open={!!confirm} onClose={() => setConfirm(null)} title={confirm?.length === 1 ? `Delete ${confirm[0].name}?` : `Delete ${confirm?.length ?? 0} items?`}>
        <div className="px-1 pb-5 text-[14px] text-ink/60">They are removed from the phone for good.</div>
        <div className="flex justify-end gap-2">
          <GhostButton onClick={() => setConfirm(null)}>Cancel</GhostButton>
          <SolidButton onClick={() => confirm && void remove(confirm)}>Delete</SolidButton>
        </div>
      </Sheet>
    </div>
  )
}

/** Each storage root, then the main one's common folders. */
function places(roots: StorageRoot[]): { path: string; label: string }[] {
  const main = roots[0]
  return [...roots.map((r) => ({ path: r.path, label: r.name })), ...(main ? QUICK.map((name) => ({ path: `${main.path}/${name}`, label: name })) : [])]
}

function SideItem({ icon, label, active, onClick }: { icon: IconSvgElement; label: string; active: boolean; onClick: () => void }) {
  return (
    <button
      className={`flex w-full items-center gap-2.5 rounded-full px-3 py-1.5 text-left text-[13.5px] ${active ? 'bg-ink/[0.09] text-ink liquid:bg-surface-strong liquid:glass-rim' : 'text-ink/65 hover:bg-ink/[0.05]'}`}
      onClick={onClick}
    >
      <Icon icon={icon} size={17} className="shrink-0" />
      <span className="truncate">{label}</span>
    </button>
  )
}

function SortHead({ label, active, desc, onClick, right = false }: { label: string; active: boolean; desc: boolean; onClick: () => void; right?: boolean }) {
  return (
    <button className={`flex items-center gap-1 ${right ? 'justify-end' : ''} ${active ? 'text-ink/75' : 'hover:text-ink/70'}`} onClick={onClick}>
      {label}
      {active ? <Icon icon={desc ? ArrowDown01Icon : ArrowUp01Icon} size={13} /> : null}
    </button>
  )
}

/** The running transfers, in a pill of their own: their progress comes many times a second and renders only this. */
function TransferPill() {
  const all = useSnapshotPart((s) => s.transfers)
  const transfers = all.filter((t) => t.state === 'running')
  if (!transfers.length) return null
  return (
    <div className="pointer-events-none absolute inset-x-0 bottom-[84px] flex justify-center">
      <div className="rounded-full bg-surface-strong px-4 py-2 text-[12.5px] liquid:glass-panel">
        {transfers.length === 1
          ? `${transfers[0].direction === 'in' ? 'Downloading' : 'Adding'} ${transfers[0].name}, ${Math.floor((transfers[0].done / Math.max(1, transfers[0].size)) * 100)}%`
          : `${transfers.length} transfers running, ${Math.floor((transfers.reduce((n, t) => n + t.done, 0) / Math.max(1, transfers.reduce((n, t) => n + t.size, 0))) * 100)}%`}
      </div>
    </div>
  )
}

/** What a row does, the same object for every row and every render. */
type RowDo = {
  click: (entry: PhoneEntry, e: MouseEvent) => void
  open: (entry: PhoneEntry) => void
  hover: (entry: PhoneEntry) => void
  dragStart: (entry: PhoneEntry, e: DragEvent) => void
  rename: (entry: PhoneEntry, name: string) => void
}

const FileRow = memo(function FileRow({ entry, selected, renaming, on }: { entry: PhoneEntry; selected: boolean; renaming: boolean; on: RowDo }) {
  return (
    <div
      id={`row-${entry.path}`}
      data-path={entry.path}
      className={`file-row grid h-10 cursor-default grid-cols-[minmax(0,1fr)_180px_90px] items-center gap-3 rounded-[12px] px-3 text-[13.5px] ${selected ? 'bg-ink/[0.1] liquid:bg-surface-strong liquid:glass-rim' : 'hover:bg-ink/[0.04]'}`}
      onClick={(e) => on.click(entry, e)}
      onDoubleClick={() => on.open(entry)}
      onMouseEnter={() => on.hover(entry)}
      draggable={!renaming}
      onDragStart={(e) => on.dragStart(entry, e)}
    >
      <div className="flex min-w-0 items-center gap-2.5">
        <Icon icon={iconOf(entry)} size={18} className={`shrink-0 ${entry.dir ? 'text-ink/75' : 'text-ink/50'}`} />
        {renaming ? <RenameField name={entry.name} onDone={(name) => on.rename(entry, name)} /> : <span className="truncate">{entry.name}</span>}
      </div>
      <span className="truncate text-ink/50">{dateLabel(entry.modified)}</span>
      <span className="truncate text-right text-ink/50">{entry.dir ? '' : bytesLabel(entry.size)}</span>
    </div>
  )
})

/** Inline name field: Enter keeps, Esc or leaving it without a change keeps the old name. */
function RenameField({ name, onDone }: { name: string; onDone: (name: string) => void }) {
  const [value, setValue] = useState(name)
  const field = useRef<HTMLInputElement>(null)
  useEffect(() => {
    const input = field.current
    if (!input) return
    input.focus()
    const dot = name.lastIndexOf('.')
    input.setSelectionRange(0, dot > 0 ? dot : name.length)
  }, [name])
  return (
    <input
      ref={field}
      className="selectable min-w-0 flex-1 rounded-[8px] bg-surface-strong px-2 py-1 outline-none"
      value={value}
      onChange={(e) => setValue(e.target.value)}
      onClick={(e) => e.stopPropagation()}
      onDoubleClick={(e) => e.stopPropagation()}
      onBlur={() => onDone(value)}
      onKeyDown={(e) => {
        if (e.key === 'Enter') onDone(value)
        if (e.key === 'Escape') onDone(name)
      }}
    />
  )
}
