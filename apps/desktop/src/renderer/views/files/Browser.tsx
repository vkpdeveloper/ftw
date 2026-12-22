import {
  ArrowLeft01Icon,
  ArrowRight01Icon,
  Cancel01Icon,
  ChartRingIcon,
  Clock01Icon,
  Copy01Icon,
  Delete02Icon,
  Download04Icon,
  Folder01Icon,
  FolderAddIcon,
  PencilEdit02Icon,
  PinIcon,
  PinOffIcon,
  SdCardIcon,
  Search01Icon,
  SmartPhone01Icon,
  Undo02Icon,
} from '@hugeicons/core-free-icons'
import { AnimatePresence } from 'motion/react'
import { useCallback, useEffect, useLayoutEffect, useMemo, useRef, useState, type DragEvent, type MouseEvent } from 'react'
import type { PhoneItem } from '../../../shared/bridge'
import { clashesOf, settle, type Clash, type Named } from '../../../shared/clashes'
import { moveInto } from '../../../shared/filemove'
import { canMoveTo, crumbsOf, folderLabel, goBack, goForward, goTo, parentOf, placeKey, rootOf, startNav, whereLabel, type Nav, type Place } from '../../../shared/filenav'
import { movePins, pinLabels, readPins, togglePin } from '../../../shared/filepins'
import { imageUrl, previewOf, thumbId } from '../../../shared/items'
import type { PhoneEntry, StorageRoot, TrashedEntry } from '../../../shared/protocol'
import { SpringLoad } from '../../../shared/springload'
import { cache, calm, phoneNow, request, RequestError, useHasFeature, useRequest, useSnapshotPart, type Load } from '../../lib/calm'
import { bytesLabel, shortDate } from '../../lib/format'
import { useSaveLabel } from '../../lib/savefolder'
import { ContextMenu, ContextMenuContent, ContextMenuItem, ContextMenuSeparator, ContextMenuTrigger } from '../../ui/ContextMenu'
import { OpenWithMenu, useCanCopyFiles, useItemActions } from '../../ui/ItemMenu'
import { Empty, GhostButton, Icon, Pill, PillField, RoundButton, Sheet, Skeleton, SolidButton, useToast } from '../../ui/kit'
import { Viewer, type ViewerEntry } from '../../ui/Viewer'
import { ClashSheet, type ClashQuestion } from './Clashes'
import { COLUMNS, FileRow, FileTile, FootButton, pictured, SectionLabel, SideItem, SortHead, ViewSwitch, type Row, type RowDo } from './parts'
import { StorageHead, useUsage, type UsageTab } from './Storage'

type SortKey = 'name' | 'when' | 'size'
type Sort = { key: SortKey; desc: boolean }
type Listing = { path: string; entries: PhoneEntry[] }
type Section = { title?: string; rows: Row[] }

/** Files small enough to fetch on hover, so a drag can start right away. */
const PREFETCH_MAX = 64 * 1024 * 1024
/** Marks a drag of phone files inside this page. */
const PHONE_DRAG = 'application/x-calmos-phone-files'
/** Where a drop on the sidebar's Trash lands; no path of the phone looks like it. */
const TRASH_DROP = 'trash:'
const VIEW_KEY = 'calmos.filesView'
const PINS_KEY = 'calmos.filesPins'
/** Typing pauses this long before the phone is asked. */
const SEARCH_WAIT_MS = 180
const SEARCH_LIMIT = 60
/** Undo stays up longer than a plain toast. */
const UNDO_MS = 8_000

const START_SORT: Record<Place['kind'], Sort> = {
  folder: { key: 'name', desc: false },
  recent: { key: 'when', desc: true },
  trash: { key: 'when', desc: true },
  usage: { key: 'size', desc: true },
}

const fileItem = (entry: PhoneEntry): PhoneItem => ({ kind: 'file', ...entry })
const errorText = (error: unknown) => (error instanceof RequestError ? error.message : 'Could not do that')
const dateLabel = (time: number) => (time ? shortDate(time) : '')
const itemsLabel = (count: number) => (count === 1 ? '1 item' : `${count} items`)
const named = (entries: PhoneEntry[]) => (entries.length === 1 ? entries[0].name : itemsLabel(entries.length))
/** A field or a menu has the keys. */
const typing = (target: EventTarget | null) => !!(target as HTMLElement | null)?.closest?.('input, textarea, [role="menu"]')

/** "New folder", then "New folder 2" and so on. */
function freeFolderName(entries: PhoneEntry[]): string {
  const taken = new Set(entries.map((e) => e.name.toLowerCase()))
  let name = 'New folder'
  for (let i = 2; taken.has(name.toLowerCase()); i++) name = `New folder ${i}`
  return name
}

/** What the last listing was stays up, dimmed, while a place with nothing cached loads. */
function useKeptLoad<T>(load: Load<T>): { load: Load<T>; stale: boolean } {
  const last = useRef(load)
  const stale = load.state === 'loading'
  if (!stale) last.current = load
  return { load: stale ? last.current : load, stale }
}

/** Files anywhere on the phone whose names hold what is typed; null until there is an answer for it. */
function useWholeSearch(query: string, on: boolean) {
  const [found, setFound] = useState<{ q: string; entries: PhoneEntry[] } | null>(null)
  const q = query.trim()
  const ask = on && q.length >= 2
  const [round, setRound] = useState(0)
  useEffect(() => {
    if (!ask) return setFound(null)
    let alive = true
    const timer = setTimeout(() => {
      request('files.search', { q, limit: SEARCH_LIMIT })
        .then((r) => alive && setFound({ q, entries: r.entries }))
        .catch(() => alive && setFound({ q, entries: [] }))
    }, SEARCH_WAIT_MS)
    return () => {
      alive = false
      clearTimeout(timer)
    }
  }, [q, ask, round])
  return { entries: found?.entries ?? null, looking: ask && found?.q !== q, again: useCallback(() => setRound((n) => n + 1), []) }
}

const storedView = () => {
  try {
    return localStorage.getItem(VIEW_KEY) === 'grid' ? 'grid' : 'list'
  } catch {
    return 'list'
  }
}

/** The folders in the side list, kept here for each phone. */
function usePins(phoneId: string, home: string) {
  const key = `${PINS_KEY}.${phoneId}`
  const [pins, setPins] = useState<string[]>(() => {
    try {
      return readPins(localStorage.getItem(key), home)
    } catch {
      return readPins(null, home)
    }
  })
  const change = useCallback(
    (next: (pins: string[]) => string[]) =>
      setPins((now) => {
        const list = next(now)
        if (list === now) return now
        try {
          localStorage.setItem(key, JSON.stringify(list))
        } catch {
          // Storage full or off: they last as long as the page.
        }
        return list
      }),
    [key],
  )
  return [pins, change] as const
}

/** The picture under the pointer while phone files are dragged inside the page. */
function dragChip(e: DragEvent, text: string) {
  const chip = document.createElement('div')
  chip.textContent = text
  chip.className = 'fixed -left-[999px] top-0 max-w-[260px] truncate rounded-full bg-ink px-4 py-2 text-[13px] font-medium text-bg'
  document.body.append(chip)
  e.dataTransfer.setDragImage(chip, -12, 18)
  setTimeout(() => chip.remove())
}

export function Browser({ roots }: { roots: StorageRoot[] }) {
  const toast = useToast()
  const phoneId = useSnapshotPart((s) => s.phone?.id ?? '')
  /** The phone moves files, keeps a Trash, draws thumbnails, and lists recent files and storage use. Older ones only browse. */
  const manager = useHasFeature('filesManager')
  const searches = useHasFeature('filesSearch')
  /** The phone lets a file that arrived take the place of one with its name. */
  const replaces = useHasFeature('filesReplace')
  const home = roots[0]?.path ?? '/storage/emulated/0'
  const [pins, setPins] = usePins(phoneId, home)
  const [nav, setNav] = useState<Nav>(() => startNav({ kind: 'folder', path: home }))
  const place = nav.at
  const folder = place.kind === 'folder' ? place.path : null

  const listing = useRequest('files.list', folder === null ? null : { path: folder })
  const recent = useRequest('files.recent', place.kind === 'recent' ? { limit: 100 } : null)
  const trashed = useRequest('files.trashed', place.kind === 'trash' ? {} : null)
  const usage = useUsage(place.kind === 'usage' ? place.path : null)
  const [usageTab, setUsageTab] = useState<UsageTab>('folders')

  const [query, setQuery] = useState('')
  const filter = query.trim().toLowerCase()
  const whole = useWholeSearch(query, searches && (place.kind === 'folder' || place.kind === 'recent'))
  const [view, setView] = useState<'list' | 'grid'>(storedView)
  const [sorts, setSorts] = useState(START_SORT)
  const sort = sorts[place.kind]
  const [selected, setSelected] = useState<Set<string>>(new Set())
  const anchor = useRef<string | null>(null)
  const [renaming, setRenaming] = useState<string | null>(null)
  const [confirm, setConfirm] = useState<{ entries: PhoneEntry[]; ids?: string[]; all?: boolean } | null>(null)
  const [clash, setClash] = useState<ClashQuestion | null>(null)
  const [viewing, setViewing] = useState<number | null>(null)
  const [menuFor, setMenuFor] = useState<Row | null>(null)
  const renameAfterMenu = useRef<string | null>(null)
  /** Picked once the folder they are in has loaded. */
  const pickNext = useRef<string[] | null>(null)
  const ready = useRef(new Set<string>())
  const actions = useItemActions()
  const canCopyFiles = useCanCopyFiles()

  // ---- what is listed ----------------------------------------------------------

  const usageLoad: Load<Listing> = useMemo(
    () =>
      usage.load.state === 'ready'
        ? { state: 'ready', data: { path: '', entries: usageTab === 'folders' ? usage.load.data.items : usage.load.data.biggest } }
        : usage.load.state === 'error'
          ? { state: 'error', code: 'failed', message: usage.load.message }
          : { state: 'loading' },
    [usage.load.state, usage.load.state === 'ready' ? usage.load.data : null, usageTab],
  )
  const asked: Load<{ entries: PhoneEntry[] }> =
    place.kind === 'folder' ? listing[0] : place.kind === 'recent' ? recent[0] : place.kind === 'usage' ? usageLoad : trashed[0].state === 'ready' ? { state: 'ready', data: { entries: trashed[0].data.items } } : trashed[0]
  const kept = useKeptLoad(asked)
  // Adding up a phone takes a while, and another place's rows under it would read as its answer.
  const { load, stale } = place.kind === 'usage' ? { load: asked, stale: false } : kept

  const sections = useMemo<Section[]>(() => {
    const all = load.state === 'ready' ? load.data.entries : []
    const time = (e: PhoneEntry) => (e as TrashedEntry).deleted ?? e.added ?? e.modified
    const biggest = place.kind === 'usage' ? Math.max(1, ...all.map((e) => e.size)) : 1
    const row = (entry: PhoneEntry, away: boolean): Row => ({
      key: place.kind === 'trash' ? ((entry as TrashedEntry).id ?? entry.path) : entry.path,
      entry,
      where: away ? whereLabel(roots, entry.path) : undefined,
      when: dateLabel(time(entry)),
      share: place.kind === 'usage' ? entry.size / biggest : undefined,
    })
    const dir = sort.desc ? -1 : 1
    const order = (a: PhoneEntry, b: PhoneEntry) => {
      if (place.kind === 'folder' && a.dir !== b.dir) return a.dir ? -1 : 1
      const by = sort.key === 'name' ? a.name.localeCompare(b.name, undefined, { numeric: true, sensitivity: 'base' }) : sort.key === 'size' ? a.size - b.size : time(a) - time(b)
      return by * dir || a.name.localeCompare(b.name)
    }
    // Hidden files stay out of the way, but they take space like any other, and from the Trash they can still be put back.
    const visible = all.filter((e) => (place.kind === 'usage' ? e.size > 0 : place.kind === 'trash' || !e.name.startsWith('.')) && (!filter || e.name.toLowerCase().includes(filter)))
    const away = place.kind === 'recent' || place.kind === 'trash' || (place.kind === 'usage' && usageTab === 'files')
    const here = visible.sort(order).map((e) => row(e, away))
    if (!filter || !whole.entries) return [{ rows: here }]
    const shown = new Set(here.map((r) => r.key))
    const elsewhere = whole.entries.filter((e) => !shown.has(e.path)).map((e) => row(e, true))
    const title = place.kind === 'folder' ? `In ${folderLabel(roots, place.path)}` : 'Recent'
    return [
      ...(here.length ? [{ title, rows: here }] : []),
      ...(elsewhere.length ? [{ title: here.length ? 'Elsewhere on the phone' : 'On the phone', rows: elsewhere }] : []),
    ]
  }, [load, filter, whole.entries, sort, place, usageTab, roots])
  const rows = useMemo(() => sections.flatMap((s) => s.rows), [sections])
  const picked = rows.filter((r) => selected.has(r.key))
  const entriesOf = (list: Row[]) => list.map((r) => r.entry)

  const viewable = useMemo(() => (place.kind === 'trash' ? [] : rows.filter((r) => !r.entry.dir)), [rows, place.kind])
  const viewerEntries = useMemo<ViewerEntry[]>(
    () =>
      viewable.map(({ key, entry }) => ({
        key,
        item: fileItem(entry),
        preview: previewOf(entry.name, entry.mime),
        detail: `${dateLabel(entry.modified)}, ${bytesLabel(entry.size)}`,
        thumb: manager && phoneId && pictured(entry) ? imageUrl('file', phoneId, thumbId(entry)) : undefined,
      })),
    [viewable, manager, phoneId],
  )

  const reload = useCallback(() => {
    if (place.kind === 'folder') listing[1]()
    if (place.kind === 'recent') recent[1]()
    if (place.kind === 'trash') trashed[1]()
    if (filter) whole.again()
  }, [place.kind, listing[1], recent[1], trashed[1], filter, whole.again])

  useEffect(() => {
    if (!pickNext.current || stale || load.state !== 'ready') return
    const keys = pickNext.current.filter((key) => rows.some((r) => r.key === key))
    pickNext.current = null
    if (!keys.length) return
    setSelected(new Set(keys))
    anchor.current = keys[0]
    requestAnimationFrame(() => rowElement(keys[0])?.scrollIntoView({ block: 'nearest' }))
  }, [rows, stale, load.state])

  // ---- moving about ------------------------------------------------------------

  /** Another place: what was picked and typed belongs to the one left. */
  const arrive = (next: Nav) => {
    if (next === nav) return
    setNav(next)
    setSelected(new Set())
    setQuery('')
    setRenaming(null)
    anchor.current = null
  }
  const go = (to: Place) => {
    // The place it is already in, with something typed: that asks for the place itself.
    if (placeKey(to) === placeKey(place)) return setQuery('')
    arrive(goTo(nav, to))
  }
  const goFolder = (path: string) => go({ kind: 'folder', path })
  const showInFolder = (entry: PhoneEntry) => {
    pickNext.current = [entry.path]
    goFolder(parentOf(entry.path))
    setQuery('')
  }

  const open = (row: Row) => {
    if (place.kind === 'trash') return toast('Put it back to open it')
    if (row.entry.dir) return go(place.kind === 'usage' ? { kind: 'usage', path: row.entry.path } : { kind: 'folder', path: row.entry.path })
    setViewing(viewable.findIndex((r) => r.key === row.key))
  }

  const click = (row: Row, e: MouseEvent) => {
    if (e.shiftKey && anchor.current) {
      const from = rows.findIndex((x) => x.key === anchor.current)
      const to = rows.findIndex((x) => x.key === row.key)
      const [a, b] = from < to ? [from, to] : [to, from]
      setSelected(new Set(rows.slice(Math.max(0, a), b + 1).map((x) => x.key)))
      return
    }
    anchor.current = row.key
    if (e.metaKey || e.ctrlKey) {
      setSelected((s) => {
        const next = new Set(s)
        if (next.has(row.key)) next.delete(row.key)
        else next.add(row.key)
        return next
      })
    } else setSelected(new Set([row.key]))
  }

  const sortBy = (key: SortKey) => setSorts((s) => ({ ...s, [place.kind]: s[place.kind].key === key ? { key, desc: !s[place.kind].desc } : { key, desc: key !== 'name' } }))
  const changeView = (next: 'list' | 'grid') => {
    setView(next)
    try {
      localStorage.setItem(VIEW_KEY, next)
    } catch {
      // Storage full or off: the list next time.
    }
  }

  // ---- doing things ------------------------------------------------------------

  /**
   * What still goes once the person said what happens to names that are taken,
   * and what of it replaces. Null when they called it off, or it is all skipped.
   */
  const askClashes = async <T extends Named>(coming: T[], there: Named[], to: string, trash: ClashQuestion['trash']) => {
    const clashes: Clash<T>[] = clashesOf(coming, there)
    if (phoneNow() !== phoneId) return null
    if (!clashes.length) return { go: coming, replace: [] as T[] }
    const picks = await new Promise<Parameters<ClashQuestion['answer']>[0]>((answer) => setClash({ clashes, to, trash, answer }))
    if (!mounted.current) return null
    setClash(null)
    const settled = picks && settle(coming, clashes, picks)
    return settled?.go.length ? settled : null
  }
  /** What is in a phone folder now. Nothing when it can't be read: then nothing is replaced either, and both are kept. */
  const inFolder = (path: string): Promise<Named[]> => request('files.list', { path }).then((r) => r.entries, () => [])
  const saveLabel = useSaveLabel()

  const download = async (entries: PhoneEntry[]) => {
    if (!entries.length) return
    const plan = await askClashes(entries, await calm.invoke('savedNames', entries.map((e) => e.name)), saveLabel, 'computer')
    if (plan) await calm.invoke('filesDownload', plan.go, plan.replace.map((e) => e.path))
  }
  /** The one the viewer shows, which is here already. */
  const saveShown = async (entry: PhoneEntry) => {
    const plan = await askClashes([entry], await calm.invoke('savedNames', [entry.name]), saveLabel, 'computer')
    if (plan) await calm.invoke('itemSave', fileItem(entry), plan.replace.length > 0)
  }
  const copy = (entries: PhoneEntry[]) => {
    if (entries.some((e) => e.dir)) return toast('Use Download for folders')
    void actions.copyFiles(entries.map(fileItem))
  }

  const upload = async (paths: string[], to: string) => {
    if (!paths.length) return
    const [files, there] = await Promise.all([calm.invoke('localFiles', paths), inFolder(to)])
    const plan = await askClashes(files, there, folderLabel(roots, to), replaces ? 'phone' : null)
    if (!plan) return
    // One that can't be read here still goes along, to be counted as not sent.
    const lost = paths.filter((path) => !files.some((f) => f.path === path))
    await calm.invoke('filesUpload', to, [...plan.go.map((f) => f.path), ...lost], folderLabel(roots, to), plan.replace.map((f) => f.path))
    usage.forget()
    cache.refresh(phoneId, ['files.list', 'files.roots', 'files.trashed'], true)
  }

  const newFolder = async () => {
    if (!folder || load.state !== 'ready') return
    try {
      const { entry } = await request('files.mkdir', { path: folder, name: freeFolderName(load.data.entries) })
      setQuery('')
      reload()
      setSelected(new Set([entry.path]))
      setRenaming(entry.path)
    } catch (error) {
      toast(errorText(error))
    }
  }

  const rename = async ({ entry }: Row, name: string) => {
    setRenaming(null)
    if (!name.trim() || name === entry.name) return
    try {
      const reply = await request('files.rename', { path: entry.path, name: name.trim() })
      setSelected(new Set([reply.entry.path]))
      setPins((all) => movePins(all, entry.path, reply.entry.path))
      usage.forget()
      reload()
    } catch (error) {
      toast(errorText(error))
    }
  }

  const move = async (entries: PhoneEntry[], to: string) => {
    if (!manager) return toast('Update CalmOS on the phone to move files here')
    if (!canMoveTo(entries, to)) return
    // One that is in there already stays as it is.
    const coming = entries.filter((e) => parentOf(e.path) !== to)
    const plan = await askClashes(coming, await inFolder(to), folderLabel(roots, to), replaces ? 'phone' : null)
    if (!plan) return
    try {
      const { entries: moved, failed, kept, went } = await moveInto(request, plan.go, to, plan.replace)
      toast(
        failed
          ? `${itemsLabel(failed)} could not be moved`
          : kept
            ? `Moved, but ${itemsLabel(kept)} could not replace the old one`
            : `Moved ${named(moved)} to ${folderLabel(roots, to)}${plan.replace.length ? `, old ${plan.replace.length === 1 ? 'one' : 'ones'} in Trash` : ''}`,
      )
      for (const { from, to: at } of went) setPins((all) => movePins(all, from, at))
      usage.forget()
      if (placeKey(latest.current.place) === `folder:${to}`) pickNext.current = moved.map((e) => e.path)
      cache.refresh(phoneId, ['files.list', 'files.trashed'], true)
      latest.current.reload()
    } catch (error) {
      toast(errorText(error))
    }
  }

  const pin = (entry: PhoneEntry) => {
    const on = !pins.includes(entry.path)
    setPins((all) => togglePin(all, entry.path))
    toast(on ? `${entry.name} is in the sidebar` : `${entry.name} is off the sidebar`)
  }

  /** The last things put in the Trash, for Undo and Cmd Z. */
  const undoable = useRef<string[] | null>(null)
  const putBack = async (ids: string[]) => {
    undoable.current = null
    try {
      const { entries, failed } = await request('files.restore', { ids })
      toast(failed ? `${itemsLabel(failed)} could not be put back` : `Put back ${named(entries)}`)
      usage.forget()
      if (latest.current.place.kind === 'folder') pickNext.current = entries.map((e) => e.path)
      cache.refresh(phoneId, ['files.list', 'files.trashed'], true)
      latest.current.reload()
    } catch (error) {
      toast(errorText(error))
    }
    setSelected(new Set())
  }

  /** To the Trash at once, with Undo. A phone without one deletes for good, so that asks first. */
  const remove = async (entries: PhoneEntry[]) => {
    if (!entries.length) return
    if (!manager) return setConfirm({ entries })
    try {
      const { items, failed } = await request('files.trash', { paths: entries.map((e) => e.path) })
      const ids = items.map((i) => i.id)
      undoable.current = ids
      const text = failed ? `Moved ${itemsLabel(items.length)} to Trash, ${failed} stayed` : `Moved ${named(items)} to Trash`
      toast(text, { label: 'Undo', run: () => void putBack(ids), ms: UNDO_MS })
      if (place.kind === 'usage' && !failed) usage.removed(entries)
      else usage.forget()
    } catch (error) {
      toast(errorText(error))
    }
    setSelected(new Set())
    latest.current.reload()
  }

  /** Gone for good: from the Trash, or on a phone that has none. */
  const erase = async () => {
    const what = confirm
    setConfirm(null)
    if (!what) return
    try {
      const { deleted } = what.all
        ? await request('files.trashEmpty', {})
        : what.ids
          ? await request('files.trashEmpty', { ids: what.ids })
          : await request('files.delete', { paths: what.entries.map((e) => e.path) })
      toast(`Deleted ${itemsLabel(deleted)}`)
      undoable.current = null
      usage.forget()
      cache.refresh(phoneId, ['files.roots'], true)
    } catch (error) {
      toast(errorText(error))
    }
    setSelected(new Set())
    latest.current.reload()
  }
  const askErase = (list: Row[]) => setConfirm({ entries: entriesOf(list), ids: list.map((r) => r.key) })

  // ---- dragging ----------------------------------------------------------------

  const prefetch = ({ entry }: Row) => {
    if (place.kind === 'trash' || entry.dir || entry.size > PREFETCH_MAX || ready.current.has(entry.path)) return
    void calm.invoke('itemPrefetch', fileItem(entry)).then((ok) => ok && ready.current.add(entry.path))
  }

  /** The phone files being dragged, from here, until they land or the drag ends. */
  const dragged = useRef<PhoneEntry[] | null>(null)
  /** Where the page was when the drag came, to go back to if it leaves without a drop. */
  const dragFrom = useRef<Nav | null>(null)
  const [dragging, setDragging] = useState<'mac' | 'phone' | null>(null)
  const [aimed, setAimed] = useState<string | null>(null)

  const endDrag = () => {
    spring.end()
    dragFrom.current = null
    setDragging(null)
  }

  /** This computer can take a drag of files that are not here yet, and gets them once they are dropped. */
  const promises = useRef(false)
  useEffect(() => void calm.invoke('canDragOut').then((can) => (promises.current = can)), [])
  /** Fetches what a drag wanted, so the next one has it. The pill says when. */
  const getReady = (entries: PhoneEntry[]) => void calm.invoke('itemsReady', entries.map(fileItem)).then((ok) => ok && entries.forEach((x) => ready.current.add(x.path)))

  const dragStart = (row: Row, e: DragEvent) => {
    if (place.kind === 'trash') return e.preventDefault()
    const list = selected.has(row.key) ? picked : [row]
    if (!selected.has(row.key)) click(row, e)
    const entries = entriesOf(list)
    dragged.current = entries
    if (entries.every((x) => ready.current.has(x.path))) {
      // Real files, so it can land in any app; dropped back on this page it moves the ones on the phone.
      e.preventDefault()
      void calm.invoke('itemDrag', entries.map(fileItem))
      // A folder's copy grows old: the next drag asks again.
      for (const x of entries) if (x.dir) ready.current.delete(x.path)
      return
    }
    if (promises.current) {
      e.preventDefault()
      void calm.invoke('filesDragOut', entries, PHONE_DRAG).then((end) => {
        if (end !== 'nowhere') return
        // Finder takes files that are still on the phone; many other apps only take ones that are here.
        if (entries.every((x) => !x.dir && x.size <= PREFETCH_MAX)) getReady(entries)
        else toast('Drop folders and big files on the desktop or in a Finder window')
      })
      return
    }
    if (!manager) {
      e.preventDefault()
      void calm.invoke('itemDrag', entries.map(fileItem))
      return
    }
    e.dataTransfer.effectAllowed = 'move'
    e.dataTransfer.setData(PHONE_DRAG, String(entries.length))
    dragChip(e, named(entries))
  }

  /** A drag of its own is over. One let go outside the window wanted the files there. */
  const dragEnd = (e: DragEvent) => {
    const entries = dragged.current
    const back = dragFrom.current
    dragged.current = null
    endDrag()
    if (e.dataTransfer.dropEffect !== 'none') return
    if (back) arrive(back)
    const outside = e.clientX <= 0 || e.clientY <= 0 || e.clientX >= window.innerWidth || e.clientY >= window.innerHeight
    if (outside && entries) getReady(entries)
  }

  /** What is over the page: files from this computer, phone files from this page, or nothing it takes. */
  const dragKind = (e: DragEvent): 'mac' | 'phone' | null => {
    const types = [...e.dataTransfer.types]
    if (types.includes(PHONE_DRAG)) return 'phone'
    if (!types.includes('Files')) return null
    return dragged.current ? 'phone' : 'mac'
  }

  const onDragOver = (e: DragEvent) => {
    const kind = clash ? null : dragKind(e)
    if (!kind) return
    e.stopPropagation()
    dragFrom.current ??= nav
    if (dragging !== kind) setDragging(kind)
    const over = (e.target as HTMLElement).closest<HTMLElement>('[data-drop]')?.dataset.drop ?? null
    // The old rows are still up while a folder loads; they are not where the drop would go.
    const at = stale ? null : over
    const own = kind === 'phone' ? dragged.current : null
    const takes = at === null ? false : at === TRASH_DROP ? !!own : !own || !own.some((x) => x.dir && (at === x.path || at.startsWith(`${x.path}/`)))
    spring.over(takes ? at : null, e.clientX, e.clientY, at !== TRASH_DROP)
    const here = folder !== null && (!own || canMoveTo(own, folder))
    if (takes || (over === null && here)) {
      e.preventDefault()
      e.dataTransfer.dropEffect = kind === 'phone' && e.dataTransfer.types.includes(PHONE_DRAG) ? 'move' : 'copy'
    }
  }

  const onDrop = async (e: DragEvent) => {
    const kind = dragKind(e)
    if (!kind) return
    e.preventDefault()
    e.stopPropagation()
    const target = spring.end() ?? folder
    const own = dragged.current
    dragged.current = null
    endDrag()
    // This page's own drag says so itself, whatever files the system made of it.
    const paths = own && e.dataTransfer.types.includes(PHONE_DRAG) ? [] : [...e.dataTransfer.files].map((f) => calm.pathForFile(f)).filter(Boolean)
    let moving = kind === 'phone' && !paths.length ? own : null
    if (paths.length) {
      // Copies this app fetched for a drag are phone files coming back, whatever else was dragged since.
      const from = await calm.invoke('itemsAt', paths)
      const files = from.flatMap((item) => (item?.kind === 'file' ? [item] : []))
      // Only while the phone still has that very file there. One that changed since is a new file to add.
      const same = await Promise.all(files.map((f) => request('files.stat', { path: f.path }).then(({ entry }) => entry.size === f.size && entry.modified === f.modified, () => false)))
      if (!mounted.current) return
      if (files.length === paths.length && same.every(Boolean)) moving = files
    }
    if (target === TRASH_DROP) return moving ? remove(moving) : undefined
    if (target === null) return toast('Open a folder to add files to it')
    return moving ? move(moving, target) : upload(paths, target)
  }

  // ---- pasting -----------------------------------------------------------------

  useEffect(() => {
    if (viewing !== null || confirm || clash) return
    const onPaste = async (e: ClipboardEvent) => {
      if (typing(e.target)) return
      e.preventDefault()
      if (!folder) return toast('Open a folder to paste into it')
      const given = [...(e.clipboardData?.files ?? [])].map((f) => calm.pathForFile(f)).filter(Boolean)
      const paths = given.length ? given : await calm.invoke('clipboardFiles')
      // Gone to another phone meanwhile: it was never meant for that one.
      if (!mounted.current) return
      if (!paths.length) return toast('Copy files first, then paste them here')
      void latest.current.upload(paths, folder)
    }
    const onCopy = (e: ClipboardEvent) => {
      if (typing(e.target) || !latest.current.picked.length || !canCopyFiles || place.kind === 'trash') return
      // Text picked on the page is what the person means to copy.
      if (window.getSelection()?.toString()) return
      e.preventDefault()
      latest.current.copy(entriesOf(latest.current.picked))
    }
    document.addEventListener('paste', onPaste)
    document.addEventListener('copy', onCopy)
    return () => {
      document.removeEventListener('paste', onPaste)
      document.removeEventListener('copy', onCopy)
    }
  }, [folder, place.kind, viewing, confirm, clash, canCopyFiles])

  // ---- keys --------------------------------------------------------------------

  const list = useRef<HTMLDivElement>(null)
  const rowElement = (key: string) => list.current?.querySelector<HTMLElement>(`[data-key="${CSS.escape(key)}"]`)
  /** How many tiles sit in a line of the grid. */
  const perLine = () => {
    const tiles = [...(list.current?.querySelectorAll<HTMLElement>('[data-key]') ?? [])]
    const top = tiles[0]?.offsetTop
    const next = tiles.findIndex((t) => t.offsetTop !== top)
    return next < 1 ? Math.max(1, tiles.length) : next
  }

  // Keys work while nothing else (a field, the viewer, a sheet) has them.
  useEffect(() => {
    if (viewing !== null || confirm || clash || renaming) return
    const onKey = (e: KeyboardEvent) => {
      const mod = e.metaKey || e.ctrlKey
      if (typing(e.target)) {
        if (e.key === 'Escape' && (e.target as HTMLElement).closest('[data-find]')) {
          setQuery('')
          ;(e.target as HTMLElement).blur()
        }
        return
      }
      const take = () => e.preventDefault()
      if ((mod && e.key === '[') || (e.altKey && e.key === 'ArrowLeft')) {
        take()
        arrive(goBack(nav))
      } else if ((mod && e.key === ']') || (e.altKey && e.key === 'ArrowRight')) {
        take()
        arrive(goForward(nav))
      } else if (mod && e.key === 'ArrowUp') {
        take()
        if ('path' in place && place.path !== rootOf(roots, place.path)?.path) {
          pickNext.current = [place.path]
          go({ kind: place.kind, path: parentOf(place.path) })
        }
      } else if (mod && e.key.toLowerCase() === 'a') {
        take()
        setSelected(new Set(rows.map((x) => x.key)))
      } else if (mod && e.key.toLowerCase() === 'z' && !e.shiftKey && undoable.current) {
        take()
        void putBack(undoable.current)
      } else if (e.key === 'Escape') {
        setSelected(new Set())
      } else if ((e.key === 'Enter' || e.key === ' ' || (mod && e.key === 'ArrowDown')) && picked.length === 1) {
        // A focused button keeps its own Enter and Space.
        if ((e.target as HTMLElement | null)?.closest('button') && e.key !== 'ArrowDown') return
        take()
        open(picked[0])
      } else if ((e.key === 'Delete' || (mod && e.key === 'Backspace')) && picked.length) {
        take()
        if (place.kind === 'trash') askErase(picked)
        else void remove(entriesOf(picked))
      } else if (e.key.startsWith('Arrow') && !mod) {
        const across = e.key === 'ArrowLeft' || e.key === 'ArrowRight'
        if (across && view !== 'grid') return
        take()
        const step = (across || view !== 'grid' ? 1 : perLine()) * (e.key === 'ArrowDown' || e.key === 'ArrowRight' ? 1 : -1)
        const at = rows.findIndex((x) => x.key === anchor.current)
        const next = rows[at < 0 ? 0 : Math.min(rows.length - 1, Math.max(0, at + step))]
        if (!next) return
        anchor.current = next.key
        setSelected(new Set([next.key]))
        rowElement(next.key)?.scrollIntoView({ block: 'nearest' })
      }
    }
    // The back and forward buttons of a mouse.
    const onButton = (e: globalThis.MouseEvent) => {
      if (e.button === 3) arrive(goBack(nav))
      if (e.button === 4) arrive(goForward(nav))
    }
    window.addEventListener('keydown', onKey)
    window.addEventListener('mouseup', onButton)
    return () => {
      window.removeEventListener('keydown', onKey)
      window.removeEventListener('mouseup', onButton)
    }
  })

  // Right-click acts on the selection when the row is in it, like Finder; otherwise it selects just that row.
  const onContextMenu = (e: MouseEvent) => {
    const key = (e.target as HTMLElement).closest<HTMLElement>('[data-key]')?.dataset.key
    const row = key && !renaming ? rows.find((x) => x.key === key) : undefined
    if (!row) return e.preventDefault()
    if (!selected.has(row.key)) {
      anchor.current = row.key
      setSelected(new Set([row.key]))
    }
    setMenuFor(row)
  }
  const targets = menuFor ? (selected.has(menuFor.key) ? picked : [menuFor]) : []
  const targetFiles = entriesOf(targets).filter((x) => !x.dir)
  const allFiles = targets.length > 0 && targetFiles.length === targets.length
  const one = targets.length === 1 ? targets[0] : null

  // Rows get handlers that never change and call the newest closures, so a memoised row renders again only when its own entry or marks do.
  const latest = useRef({ click, open, prefetch, dragStart, rename, reload, place, picked, upload, copy, go, arrive, dragFrom, toast })
  latest.current = { click, open, prefetch, dragStart, rename, reload, place, picked, upload, copy, go, arrive, dragFrom, toast }
  const rowDo = useMemo<RowDo>(
    () => ({
      click: (row, e) => latest.current.click(row, e),
      open: (row) => latest.current.open(row),
      hover: (row) => latest.current.prefetch(row),
      dragStart: (row, e) => latest.current.dragStart(row, e),
      rename: (row, name) => void latest.current.rename(row, name),
    }),
    [],
  )
  const spring = useMemo(
    () =>
      new SpringLoad({
        open: (path) => latest.current.go({ kind: 'folder', path }),
        target: setAimed,
        left: () => {
          const back = dragFrom.current
          dragFrom.current = null
          setDragging(null)
          if (back) latest.current.arrive(back)
        },
      }),
    [],
  )
  useEffect(() => () => void spring.end(), [spring])
  // A drag that went to another app ends without a word: the next plain move of the mouse says it is over.
  useEffect(() => {
    const onMove = (e: globalThis.MouseEvent) => {
      if (!e.buttons && dragged.current) dragged.current = null
    }
    window.addEventListener('mousemove', onMove)
    return () => window.removeEventListener('mousemove', onMove)
  }, [])

  const mounted = useRef(true)
  useEffect(() => {
    mounted.current = true
    return () => void (mounted.current = false)
  }, [])

  // The pill and toasts sit clear of the strip under the list, whose buttons they would cover.
  useLayoutEffect(() => {
    const { style } = document.documentElement
    style.setProperty('--toast-lift', '52px')
    return () => void style.removeProperty('--toast-lift')
  }, [])

  // ---- the page ----------------------------------------------------------------

  const crumbs = 'path' in place ? crumbsOf(roots, place.path) : null
  if (crumbs && place.kind === 'usage' && roots.length === 1) crumbs[0].name = 'Storage'
  const usageRoot = place.kind === 'usage' ? (roots.find((r) => r.path === place.path) ?? null) : null
  const sideTitle = place.kind === 'recent' ? 'Recents' : place.kind === 'trash' ? 'Trash' : ''
  const drops = place.kind === 'folder' || place.kind === 'recent'
  const size = entriesOf(picked).reduce((n, e) => n + e.size, 0)
  const root = 'path' in place ? rootOf(roots, place.path) : roots[0]
  const intoHere = dragging !== null && aimed === null && folder !== null && (dragging === 'mac' || !dragged.current || canMoveTo(dragged.current, folder))
  const grid = view === 'grid' && place.kind !== 'usage'
  const loading = load.state === 'loading'
  const empty = load.state === 'ready' && !stale && !rows.length && !whole.looking

  const cells = (list: Row[]) =>
    list.map((row) => {
      const Cell = grid ? FileTile : FileRow
      return <Cell key={row.key} row={row} selected={selected.has(row.key)} renaming={renaming === row.key} aimed={aimed === row.entry.path && row.entry.dir} thumbs={manager && place.kind !== 'trash'} drops={drops} on={rowDo} />
    })

  return (
    <div
      className="mx-auto grid h-full max-w-[1240px] grid-cols-[200px_minmax(0,1fr)] grid-rows-[auto_minmax(0,1fr)] gap-x-6 gap-y-3 px-6 pb-[84px] pt-1 max-[880px]:grid-cols-[minmax(0,1fr)] max-[880px]:grid-rows-[auto_auto_minmax(0,1fr)] max-[880px]:gap-y-2"
      onDragOver={onDragOver}
      onDragLeave={(e) => !e.currentTarget.contains(e.relatedTarget as Node | null) && spring.leave()}
      onDrop={(e) => void onDrop(e)}
      onDragEnd={dragEnd}
    >
      <h1 className="display flex h-12 items-center truncate px-3 text-[30px] leading-none max-[880px]:hidden">Phone files</h1>

      <div className="flex h-12 min-w-0 items-center gap-3">
        <div className="flex shrink-0 items-center gap-1">
          <NavButton icon={ArrowLeft01Icon} label="Back" off={!nav.back.length} onClick={() => arrive(goBack(nav))} />
          <NavButton icon={ArrowRight01Icon} label="Forward" off={!nav.forward.length} onClick={() => arrive(goForward(nav))} />
        </div>
        <nav className="flex min-w-0 flex-1 items-center text-[15px]" aria-label="Folder path">
          {crumbs ? (
            <Crumbs
              crumbs={crumbs}
              aimed={aimed}
              drops={place.kind === 'folder'}
              onOpen={(path) => go({ kind: place.kind === 'usage' ? 'usage' : 'folder', path })}
            />
          ) : (
            <span className="truncate px-2">{sideTitle}</span>
          )}
        </nav>
        {place.kind === 'usage' ? null : (
          <div className="flex shrink-0 items-center gap-2">
            <ViewSwitch view={view} onChange={changeView} />
            {folder ? <RoundButton icon={FolderAddIcon} label="New folder" onClick={() => void newFolder()} /> : null}
            <div className="w-60 max-[1000px]:w-44">
              <PillField
                value={query}
                onChange={setQuery}
                placeholder={searches && place.kind !== 'trash' ? 'Search the phone' : 'Filter this list'}
                icon={Search01Icon}
                small
                find
                trailing={
                  query ? (
                    <button aria-label="Clear" onClick={() => setQuery('')} className="grid h-8 w-8 shrink-0 place-items-center rounded-full text-ink/60 hover:bg-ink/[0.08]">
                      <Icon icon={Cancel01Icon} size={14} strokeWidth={2} />
                    </button>
                  ) : null
                }
              />
            </div>
          </div>
        )}
      </div>

      {/* Narrow windows hide the side list; its places stay reachable as pills. */}
      <div className="hidden gap-2 overflow-x-auto [scrollbar-width:none] max-[880px]:flex [&>*]:shrink-0" aria-label="Places">
        {places(roots, pins, manager).map(({ to, label }) => (
          <Pill key={placeKey(to)} active={placeKey(place) === placeKey(to)} onClick={() => go(to)}>
            {label}
          </Pill>
        ))}
      </div>

      <aside className="scroll min-h-0 max-[880px]:hidden">
        {/* In Liquid glass the places float on a glass sidebar, like Finder's. */}
        <div className="flex flex-col gap-0.5 liquid:rounded-[22px] liquid:p-1.5 liquid:glass">
          {manager ? <SideItem icon={Clock01Icon} label="Recents" active={place.kind === 'recent'} onClick={() => go({ kind: 'recent' })} /> : null}
          {roots.map((r) => (
            <div key={r.path} className="flex flex-col gap-0.5">
              <SideItem icon={r.path === home ? SmartPhone01Icon : SdCardIcon} label={r.name} drop={r.path} aimed={aimed === r.path} active={folder === r.path} onClick={() => goFolder(r.path)} />
              {r.path === home
                ? pinLabels(pins).map(({ path, name, inside }) => (
                    <ContextMenu key={path}>
                      <ContextMenuTrigger asChild>
                        <SideItem icon={Folder01Icon} label={name} inside={inside} title={whereLabel(roots, `${path}/`)} drop={path} aimed={aimed === path} active={folder === path} onClick={() => goFolder(path)} />
                      </ContextMenuTrigger>
                      <ContextMenuContent>
                        <ContextMenuItem onSelect={() => goFolder(path)}>Open</ContextMenuItem>
                        <ContextMenuItem onSelect={() => setPins((all) => togglePin(all, path))}>Remove from sidebar</ContextMenuItem>
                      </ContextMenuContent>
                    </ContextMenu>
                  ))
                : null}
            </div>
          ))}
          {manager ? <SideItem icon={Delete02Icon} label="Trash" drop={TRASH_DROP} aimed={aimed === TRASH_DROP} active={place.kind === 'trash'} onClick={() => go({ kind: 'trash' })} /> : null}
          <div className="mx-3 my-2 h-px bg-ink/[0.08]" />
          {roots.map((r) => (
            <StorageMeter key={r.path} root={r} named={roots.length > 1} active={place.kind === 'usage' && rootOf(roots, place.path) === r} onClick={manager ? () => go({ kind: 'usage', path: r.path }) : undefined} />
          ))}
        </div>
      </aside>

      <section className={`relative flex min-h-0 min-w-0 flex-col overflow-hidden rounded-[22px] bg-ink/[0.045] liquid:bg-surface liquid:glass-rim`}>
        {/* A drop would land in the folder that is open. Over the header too, so it sits above the rest. */}
        {intoHere ? <span className="pointer-events-none absolute inset-0 z-20 rounded-[22px] shadow-[inset_0_0_0_2px_color-mix(in_srgb,var(--ink)_60%,transparent)]" /> : null}
        {/* Outside the list, with the same gutter, so rows never pass under it and it needs no fill of its own. */}
        {!grid && place.kind !== 'usage' ? (
          <div className="scroll shrink-0 pl-1.5 [scrollbar-gutter:stable]">
            <div className={`h-9 border-b border-ink/[0.07] text-[12px] text-muted ${COLUMNS}`}>
              <SortHead label="Name" active={sort.key === 'name'} desc={sort.desc} onClick={() => sortBy('name')} />
              <SortHead
                label={place.kind === 'recent' ? 'Date added' : place.kind === 'trash' ? 'Date deleted' : 'Date modified'}
                active={sort.key === 'when'}
                desc={sort.desc}
                onClick={() => sortBy('when')}
                className="max-[620px]:hidden"
              />
              <SortHead label="Size" active={sort.key === 'size'} desc={sort.desc} onClick={() => sortBy('size')} className="justify-end" />
            </div>
          </div>
        ) : null}
        <ContextMenu>
          <ContextMenuTrigger asChild onContextMenu={onContextMenu}>
            <div
              ref={list}
              role="listbox"
              aria-multiselectable
              aria-label={crumbs ? crumbs[crumbs.length - 1].name : sideTitle}
              className={`scroll min-h-0 flex-1 pb-1.5 pl-1.5 transition-opacity [scrollbar-gutter:stable] ${stale ? 'opacity-50' : ''}`}
              onClick={(e) => !(e.target as HTMLElement).closest('[data-key], button') && setSelected(new Set())}
            >
              {place.kind === 'usage' && usage.load.state === 'ready' ? <StorageHead root={usageRoot} use={usage.load.data} tab={usageTab} onTab={setUsageTab} onCount={usage.count} /> : null}
              {place.kind === 'usage' && loading ? (
                <>
                  <Empty title="Adding up what is on the phone" body="It looks at every file, so a full phone can take a minute." />
                  <Skeleton count={4} />
                </>
              ) : null}
              {loading && place.kind !== 'usage' ? <Skeleton kind={grid ? 'tiles' : 'rows'} count={grid ? 12 : 8} /> : null}
              {load.state === 'error' && !stale ? (
                <Empty
                  title={load.code === 'not_found' ? 'This folder is gone' : 'Could not open this'}
                  body={load.message}
                  action={
                    place.kind === 'usage' ? (
                      <Pill onClick={usage.count}>Try again</Pill>
                    ) : (
                      <div className="flex justify-center gap-2">
                        <Pill onClick={() => goFolder(home)}>Go to {roots[0]?.name}</Pill>
                        {folder && load.code === 'not_found' && pins.includes(folder) ? <Pill onClick={() => setPins((all) => togglePin(all, folder))}>Remove from sidebar</Pill> : null}
                      </div>
                    )
                  }
                />
              ) : null}
              {empty ? (
                filter ? (
                  <Empty title="No matches" body={searches ? 'Nothing on the phone has that in its name.' : undefined} />
                ) : place.kind === 'trash' ? (
                  <Empty title="Trash is empty" body="What you delete waits here for 30 days, so you can put it back." />
                ) : place.kind === 'recent' ? (
                  <Empty title="Nothing new yet" />
                ) : place.kind === 'usage' ? (
                  <Empty title="Nothing in here takes space" />
                ) : (
                  <Empty title="This folder is empty" body="Drop files here, or copy them in Finder and paste." />
                )
              ) : null}
              {sections.map((section, i) => (
                <div key={section.title ?? i} role="group" aria-label={section.title}>
                  {section.title ? <SectionLabel>{section.title}</SectionLabel> : null}
                  {grid ? <div className="grid grid-cols-[repeat(auto-fill,minmax(124px,1fr))] gap-x-4 gap-y-5 p-3">{cells(section.rows)}</div> : <div className="pt-1">{cells(section.rows)}</div>}
                </div>
              ))}
              {filter && whole.looking ? <div className="px-3 py-4 text-[13px] text-muted">Looking on the whole phone…</div> : null}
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
            {place.kind === 'trash' ? (
              <>
                <ContextMenuItem onSelect={() => void putBack(targets.map((r) => r.key))}>{targets.length > 1 ? `Put back ${targets.length} items` : 'Put back'}</ContextMenuItem>
                <ContextMenuSeparator />
                <ContextMenuItem onSelect={() => askErase(targets)}>Delete for good</ContextMenuItem>
              </>
            ) : (
              <>
                {one?.entry.dir ? <ContextMenuItem onSelect={() => goFolder(one.entry.path)}>Open</ContextMenuItem> : null}
                {allFiles ? <ContextMenuItem onSelect={() => void actions.open(targetFiles.map(fileItem))}>Open on computer</ContextMenuItem> : null}
                {allFiles && one ? <OpenWithMenu item={fileItem(one.entry)} /> : null}
                {one && (one.where !== undefined || place.kind === 'usage') ? <ContextMenuItem onSelect={() => showInFolder(one.entry)}>Show in its folder</ContextMenuItem> : null}
                {allFiles || one ? <ContextMenuSeparator /> : null}
                <ContextMenuItem onSelect={() => void download(entriesOf(targets))}>{targets.length > 1 ? `Download ${targets.length} items` : 'Download'}</ContextMenuItem>
                {allFiles && canCopyFiles ? <ContextMenuItem onSelect={() => copy(targetFiles)}>{targets.length > 1 ? `Copy ${targets.length} files` : 'Copy'}</ContextMenuItem> : null}
                {one ? <ContextMenuItem onSelect={() => (renameAfterMenu.current = one.key)}>Rename</ContextMenuItem> : null}
                {one?.entry.dir ? <ContextMenuItem onSelect={() => pin(one.entry)}>{pins.includes(one.entry.path) ? 'Remove from sidebar' : 'Pin to sidebar'}</ContextMenuItem> : null}
                {one?.entry.dir && manager && place.kind !== 'usage' ? <ContextMenuItem onSelect={() => go({ kind: 'usage', path: one.entry.path })}>See what takes space</ContextMenuItem> : null}
                <ContextMenuSeparator />
                <ContextMenuItem onSelect={() => void remove(entriesOf(targets))}>
                  {manager ? (targets.length > 1 ? `Move ${targets.length} items to Trash` : 'Move to Trash') : targets.length > 1 ? `Delete ${targets.length} items` : 'Delete'}
                </ContextMenuItem>
              </>
            )}
          </ContextMenuContent>
        </ContextMenu>

        <div className="flex h-11 shrink-0 items-center justify-between gap-3 border-t border-ink/[0.07] pl-[18px] pr-2">
          <span className="min-w-0 truncate text-[12.5px] text-muted">
            {dragging !== null
              ? aimed === TRASH_DROP
                ? 'Drop to move to Trash'
                : aimed !== null
                  ? `Drop into ${folderLabel(roots, aimed)}, or hold to open it`
                  : folder
                    ? intoHere
                      ? `Drop to ${dragging === 'mac' ? 'add to' : 'move to'} ${folderLabel(roots, folder)}`
                      : 'Hold over a folder to open it'
                    : 'Hold over a folder to open it'
              : picked.length
                ? `${picked.length} of ${rows.length} selected${size ? `, ${bytesLabel(size)}` : ''}`
                : load.state === 'ready'
                  ? `${itemsLabel(rows.length)}${place.kind === 'trash' && rows.length ? '. Deleted for good after 30 days' : place.kind === 'folder' && root ? `, ${bytesLabel(root.free)} free` : ''}`
                  : ''}
          </span>
          <div className="flex shrink-0 items-center">
            {place.kind === 'trash' ? (
              picked.length ? (
                <>
                  <FootButton icon={Undo02Icon} label="Put back" onClick={() => void putBack(picked.map((r) => r.key))} />
                  <FootButton icon={Delete02Icon} label="Delete for good" onClick={() => askErase(picked)} />
                </>
              ) : rows.length ? (
                <FootButton icon={Delete02Icon} label="Empty Trash" onClick={() => setConfirm({ entries: load.state === 'ready' ? load.data.entries : [], all: true })} />
              ) : null
            ) : picked.length && dragging === null ? (
              <>
                <FootButton icon={Download04Icon} label="Download" onClick={() => void download(entriesOf(picked))} />
                {canCopyFiles && picked.every((r) => !r.entry.dir) ? <FootButton icon={Copy01Icon} label="Copy" onClick={() => copy(entriesOf(picked))} /> : null}
                {picked.length === 1 && picked[0].entry.dir ? (
                  <FootButton icon={pins.includes(picked[0].entry.path) ? PinOffIcon : PinIcon} label={pins.includes(picked[0].entry.path) ? 'Unpin' : 'Pin'} onClick={() => pin(picked[0].entry)} />
                ) : null}
                {picked.length === 1 ? <FootButton icon={PencilEdit02Icon} label="Rename" onClick={() => setRenaming(picked[0].key)} /> : null}
                <FootButton icon={Delete02Icon} label={manager ? 'Move to Trash' : 'Delete'} onClick={() => void remove(entriesOf(picked))} />
              </>
            ) : null}
          </div>
        </div>
      </section>

      <AnimatePresence>
        {viewing !== null && viewerEntries[viewing] ? (
          <Viewer entries={viewerEntries} index={viewing} onIndex={setViewing} onClose={() => setViewing(null)} onSave={(i) => void saveShown(viewable[i].entry)} onDelete={(i) => void remove([viewable[i].entry])} />
        ) : null}
      </AnimatePresence>

      {/* After the viewer, so deleting from it asks on top of it. */}
      <Sheet
        open={!!confirm}
        onClose={() => setConfirm(null)}
        title={confirm?.all ? 'Empty the Trash?' : confirm?.entries.length === 1 ? `Delete ${confirm.entries[0].name}?` : `Delete ${confirm?.entries.length ?? 0} items?`}
      >
        <div className="px-1 pb-5 text-[14px] text-ink/60">
          {confirm?.all ? `${itemsLabel(confirm.entries.length)} will be removed from the phone for good.` : 'Removed from the phone for good. You can’t undo this.'}
        </div>
        <div className="flex justify-end gap-2">
          <GhostButton onClick={() => setConfirm(null)}>Cancel</GhostButton>
          <SolidButton onClick={() => void erase()}>{confirm?.all ? 'Empty Trash' : 'Delete'}</SolidButton>
        </div>
      </Sheet>
      <ClashSheet question={clash} />
    </div>
  )
}

/** The side list's places, for a narrow window: each storage, the pinned folders, and the page's own. */
function places(roots: StorageRoot[], pins: string[], manager: boolean): { to: Place; label: string }[] {
  const main = roots[0]
  const folder = (path: string, label: string) => ({ to: { kind: 'folder', path } as Place, label })
  return [
    ...(manager ? [{ to: { kind: 'recent' } as Place, label: 'Recents' }] : []),
    ...roots.map((r) => folder(r.path, r.name)),
    ...pinLabels(pins).map(({ path, name, inside }) => folder(path, inside ? `${inside} / ${name}` : name)),
    ...(manager ? [{ to: { kind: 'trash' } as Place, label: 'Trash' }, ...(main ? [{ to: { kind: 'usage', path: main.path } as Place, label: 'Storage' }] : [])] : []),
  ]
}

function NavButton({ icon, label, off, onClick }: { icon: typeof ArrowLeft01Icon; label: string; off: boolean; onClick: () => void }) {
  return (
    <button aria-label={label} title={label} disabled={off} onClick={onClick} className="grid h-9 w-9 place-items-center rounded-full transition-colors hover:bg-ink/[0.08] disabled:bg-transparent disabled:opacity-25">
      <Icon icon={icon} size={20} />
    </button>
  )
}

/** The way down to this folder. A deep one keeps its first and its last two, with the rest behind the dots. */
function Crumbs({ crumbs, aimed, drops, onOpen }: { crumbs: { name: string; path: string }[]; aimed: string | null; drops: boolean; onOpen: (path: string) => void }) {
  const folded = crumbs.length > 4
  const shown = folded ? [crumbs[0], { name: '…', path: crumbs[crumbs.length - 3].path }, ...crumbs.slice(-2)] : crumbs
  return (
    <>
      {shown.map((c, i) => {
        const last = i === shown.length - 1
        return (
          <span key={`${i}:${c.path}`} className={`flex items-center ${last ? 'min-w-0' : 'min-w-[28px] shrink'}`}>
            {i > 0 ? <Icon icon={ArrowRight01Icon} size={14} className="shrink-0 text-ink/30" /> : null}
            <button
              data-drop={drops && !last ? c.path : undefined}
              title={c.name === '…' ? crumbs.slice(1, -2).map((x) => x.name).join(' / ') : c.name}
              className={`truncate rounded-[10px] px-2 py-1 ${aimed === c.path && !last ? 'spring bg-ink/[0.14] outline-2 -outline-offset-2 outline-ink/60' : 'hover:bg-ink/[0.07]'} ${last ? 'text-ink' : 'text-ink/55'}`}
              onClick={() => onOpen(c.path)}
            >
              {c.name}
            </button>
          </span>
        )
      })}
    </>
  )
}

/** How full a storage is; on a phone that can say, a click shows what takes the space. */
function StorageMeter({ root, named, active, onClick }: { root: StorageRoot; named: boolean; active: boolean; onClick?: () => void }) {
  const used = root.total ? 1 - root.free / root.total : 0
  const Tag = onClick ? 'button' : 'div'
  return (
    <Tag onClick={onClick} aria-current={active ? 'page' : undefined} className={`w-full rounded-[12px] px-3 py-2.5 text-left ${active ? 'bg-ink/[0.1] liquid:bg-surface-strong liquid:glass-rim' : onClick ? 'transition-colors hover:bg-ink/[0.05]' : ''}`}>
      <span className="flex items-center gap-3 text-[13.5px]">
        <Icon icon={ChartRingIcon} size={18} className="shrink-0 text-ink/65" />
        <span className="min-w-0 flex-1 truncate text-ink/80">{named ? root.name : 'Storage'}</span>
      </span>
      <span className="mt-2.5 block h-1 overflow-hidden rounded-full bg-ink/[0.12]">
        <span className="block h-full rounded-full bg-ink/70" style={{ width: `${used * 100}%` }} />
      </span>
      <span className="mt-1.5 block truncate text-[11.5px] text-muted">
        {bytesLabel(root.free)} free of {bytesLabel(root.total)}
      </span>
    </Tag>
  )
}
