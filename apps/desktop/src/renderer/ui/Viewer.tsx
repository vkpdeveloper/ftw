import { ArrowLeft01Icon, ArrowRight01Icon, Cancel01Icon, Copy01Icon, Download04Icon, File01Icon, LinkSquare02Icon } from '@hugeicons/core-free-icons'
import { AnimatePresence, motion } from 'motion/react'
import { useEffect, useRef, useState, type PointerEvent, type WheelEvent } from 'react'
import type { PhoneItem } from '../../shared/bridge'
import { itemUrl, type Preview } from '../../shared/items'
import { calm } from '../lib/calm'
import { useSaveLabel } from '../lib/savefolder'
import { ContextMenu, ContextMenuContent, ContextMenuTrigger } from './ContextMenu'
import { ItemMenuItems, useCanCopyFiles } from './ItemMenu'
import { Icon, Pill, RoundButton, useToast } from './kit'

export interface ViewerEntry {
  key: string
  item: PhoneItem
  preview: Preview
  /** One line under the name: when, how big. */
  detail: string
  /** URL of a small picture to show while the full one streams in. */
  thumb?: string
}

/**
 * Full-size look at phone photos and files: arrows or ←/→ to step, Esc to
 * close. Images zoom on click or scroll and pan while zoomed; at normal size
 * they drag out to other apps.
 */
export function Viewer({
  entries,
  index,
  onIndex,
  onClose,
  onDelete,
}: {
  entries: ViewerEntry[]
  index: number
  onIndex: (index: number) => void
  onClose: () => void
  /** Offered in the right-click menu when the view can delete. */
  onDelete?: (index: number) => void
}) {
  const entry = entries[index]
  const toast = useToast()
  const canCopyFiles = useCanCopyFiles()
  const folder = useSaveLabel()
  const hasPrev = index > 0
  const hasNext = index < entries.length - 1

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      // An open menu or a sheet on top has the keys.
      if ((e.target as HTMLElement | null)?.closest('[role="menu"]') || document.querySelector('[role="dialog"]')) return
      const video = document.querySelector<HTMLVideoElement>('video[data-stage]')
      // A focused player seeks with the arrows and plays with Space itself.
      if (video && e.target === video && e.key !== 'Escape') return
      if (video && e.key === ' ') {
        e.preventDefault()
        if (video.paused) void video.play()
        else video.pause()
      } else if (e.key === 'Escape' || e.key === ' ') {
        e.preventDefault()
        onClose()
      } else if (e.key === 'ArrowLeft' && hasPrev) onIndex(index - 1)
      else if (e.key === 'ArrowRight' && hasNext) onIndex(index + 1)
    }
    window.addEventListener('keydown', onKey)
    return () => window.removeEventListener('keydown', onKey)
  }, [index, hasPrev, hasNext, onIndex, onClose])

  if (!entry) return null
  const save = async () => toast((await calm.invoke('itemSave', entry.item)) ? `Saved to ${folder}` : 'Could not save that')
  const copy = async () => toast((await calm.invoke('itemCopyImage', entry.item)) ? 'Image copied' : 'Could not copy that image')
  const copyVideo = async () => {
    toast('Getting the video')
    toast((await calm.invoke('itemCopyFiles', [entry.item])) ? 'Copied, paste it in a folder' : 'Could not copy that')
  }

  return (
    // In Liquid glass the page shows through blurred, like a macOS scrim; the corners follow the window's (WINDOW_RADIUS).
    <motion.div
      className="fixed inset-0 z-40 flex flex-col bg-bg liquid:rounded-[16px] liquid:bg-[color-mix(in_srgb,var(--bg)_58%,transparent)] liquid:backdrop-blur-[40px] liquid:backdrop-saturate-150"
      initial={{ opacity: 0 }}
      animate={{ opacity: 1 }}
      exit={{ opacity: 0, transition: { duration: 0.14 } }}
      transition={{ duration: 0.18 }}
    >
      <div className="drag flex h-[64px] shrink-0 items-center gap-3 pl-[88px] pr-4">
        <div className="min-w-0 flex-1">
          <div className="truncate text-[14.5px]">{entry.item.name}</div>
          <div className="truncate text-[12px] text-ink/45">
            {entries.length > 1 ? `${index + 1} of ${entries.length} · ` : ''}
            {entry.detail}
          </div>
        </div>
        <div className="no-drag flex items-center gap-2">
          {entry.preview === 'image' ? <RoundButton icon={Copy01Icon} label="Copy image" size={36} onClick={() => void copy()} /> : null}
          {entry.preview === 'video' && canCopyFiles ? <RoundButton icon={Copy01Icon} label="Copy video" size={36} onClick={() => void copyVideo()} /> : null}
          <RoundButton icon={Download04Icon} label="Save to computer" size={36} onClick={() => void save()} />
          {entry.preview !== 'image' ? <RoundButton icon={LinkSquare02Icon} label="Open on computer" size={36} onClick={() => void calm.invoke('itemOpen', entry.item)} /> : null}
          <RoundButton icon={Cancel01Icon} label="Close" size={36} onClick={onClose} />
        </div>
      </div>
      <ContextMenu>
        <ContextMenuTrigger asChild>
          <div className="relative min-h-0 flex-1">
            <AnimatePresence mode="popLayout" initial={false}>
              <motion.div
                key={entry.key}
                className="absolute inset-0 px-16 pb-6"
                initial={{ opacity: 0, scale: 0.98 }}
                animate={{ opacity: 1, scale: 1 }}
                exit={{ opacity: 0, transition: { duration: 0.1 } }}
                transition={{ type: 'spring', stiffness: 380, damping: 34 }}
              >
                <Stage entry={entry} />
              </motion.div>
            </AnimatePresence>
            {hasPrev ? (
              <div className="absolute left-4 top-1/2 -translate-y-1/2">
                <RoundButton icon={ArrowLeft01Icon} label="Previous" size={40} onClick={() => onIndex(index - 1)} />
              </div>
            ) : null}
            {hasNext ? (
              <div className="absolute right-4 top-1/2 -translate-y-1/2">
                <RoundButton icon={ArrowRight01Icon} label="Next" size={40} onClick={() => onIndex(index + 1)} />
              </div>
            ) : null}
          </div>
        </ContextMenuTrigger>
        <ContextMenuContent>
          <ItemMenuItems item={entry.item} preview={entry.preview} onDelete={onDelete ? () => onDelete(index) : undefined} />
        </ContextMenuContent>
      </ContextMenu>
    </motion.div>
  )
}

function Stage({ entry }: { entry: ViewerEntry }) {
  switch (entry.preview) {
    case 'image':
      return <ZoomImage entry={entry} />
    case 'pdf':
      return <Pdf entry={entry} />
    case 'text':
      return <Text entry={entry} />
    case 'video':
      return <Video entry={entry} />
    case 'none':
      return <NoPreview entry={entry} />
  }
}

function Loading({ shown, label = 'Loading' }: { shown: boolean; label?: string }) {
  return shown ? <div className="pointer-events-none absolute inset-x-0 bottom-8 text-center text-[13px] text-ink/50">{label}</div> : null
}

const MAX_ZOOM = 6

function ZoomImage({ entry }: { entry: ViewerEntry }) {
  const thumb = entry.thumb
  const [loaded, setLoaded] = useState(false)
  const [failed, setFailed] = useState(false)
  const [view, setView] = useState({ scale: 1, x: 0, y: 0 })
  const box = useRef<HTMLDivElement>(null)
  const pan = useRef<{ x: number; y: number; moved: boolean } | null>(null)
  const toast = useToast()

  /** The pointer's offset from the middle of the stage. */
  const offset = (clientX: number, clientY: number) => {
    const rect = box.current?.getBoundingClientRect()
    if (!rect) return { x: 0, y: 0 }
    return { x: clientX - rect.left - rect.width / 2, y: clientY - rect.top - rect.height / 2 }
  }

  /** Zooms to [scale] keeping the point under the pointer where it is. */
  const zoomTo = (scale: number, clientX: number, clientY: number) => {
    const next = Math.min(MAX_ZOOM, Math.max(1, scale))
    if (next === 1) return setView({ scale: 1, x: 0, y: 0 })
    const p = offset(clientX, clientY)
    setView((v) => ({ scale: next, x: p.x - ((p.x - v.x) * next) / v.scale, y: p.y - ((p.y - v.y) * next) / v.scale }))
  }

  const onWheel = (e: WheelEvent) => {
    if (!loaded) return
    zoomTo(view.scale * Math.exp(-e.deltaY * 0.0025), e.clientX, e.clientY)
  }

  const onPointerDown = (e: PointerEvent) => {
    if (view.scale === 1 || e.button !== 0) return
    pan.current = { x: e.clientX, y: e.clientY, moved: false }
    e.currentTarget.setPointerCapture(e.pointerId)
  }
  const onPointerMove = (e: PointerEvent) => {
    const start = pan.current
    if (!start) return
    const dx = e.clientX - start.x
    const dy = e.clientY - start.y
    if (Math.abs(dx) + Math.abs(dy) > 3) start.moved = true
    start.x = e.clientX
    start.y = e.clientY
    setView((v) => ({ ...v, x: v.x + dx, y: v.y + dy }))
  }
  const onClick = (e: React.MouseEvent) => {
    const moved = pan.current?.moved
    pan.current = null
    if (moved || !loaded) return
    if (view.scale > 1) setView({ scale: 1, x: 0, y: 0 })
    else zoomTo(2.5, e.clientX, e.clientY)
  }

  const zoomed = view.scale > 1
  return (
    <div
      ref={box}
      // Flex, not grid: a grid's auto row grows to the photo's own height, so max-h-full never caps it and tall photos get cut off.
      className={`relative flex h-full w-full items-center justify-center overflow-hidden ${zoomed ? 'cursor-grab active:cursor-grabbing' : loaded ? 'cursor-zoom-in' : ''}`}
      onWheel={onWheel}
      onPointerDown={onPointerDown}
      onPointerMove={onPointerMove}
      onPointerUp={() => pan.current && !pan.current.moved && (pan.current = null)}
      onClick={onClick}
    >
      {thumb && !loaded ? <img src={thumb} alt="" draggable={false} className="absolute max-h-full max-w-full object-contain" style={{ height: '100%' }} /> : null}
      {failed ? (
        <NoPreview entry={entry} label="Could not load the full photo" />
      ) : (
        <motion.img
          src={itemUrl(entry.item)}
          alt={entry.item.name}
          draggable={loaded && !zoomed}
          onDragStart={(e) => {
            e.preventDefault()
            void calm.invoke('itemDrag', [entry.item])
          }}
          onLoad={() => setLoaded(true)}
          onError={() => {
            setFailed(true)
            toast('Could not load the full photo')
          }}
          className="relative max-h-full max-w-full select-none object-contain"
          style={{ opacity: loaded ? 1 : 0 }}
          animate={{ scale: view.scale, x: view.x, y: view.y }}
          transition={pan.current ? { duration: 0 } : { type: 'spring', stiffness: 420, damping: 40 }}
        />
      )}
      <Loading shown={!loaded && !failed} label="Loading full size" />
    </div>
  )
}

function Pdf({ entry }: { entry: ViewerEntry }) {
  const [loaded, setLoaded] = useState(false)
  return (
    <div className="relative h-full w-full">
      <iframe title={entry.item.name} src={itemUrl(entry.item)} onLoad={() => setLoaded(true)} className="h-full w-full rounded-[14px] bg-white" />
      <Loading shown={!loaded} />
    </div>
  )
}

function Text({ entry }: { entry: ViewerEntry }) {
  const [text, setText] = useState<{ text: string; cut: boolean } | null | undefined>(undefined)
  useEffect(() => {
    let alive = true
    void calm.invoke('itemText', entry.item).then((t) => alive && setText(t))
    return () => {
      alive = false
    }
  }, [entry.item])
  if (text === null) return <NoPreview entry={entry} label="Could not load this file" />
  return (
    <div className="relative mx-auto h-full max-w-4xl">
      {text ? (
        <pre className="scroll selectable max-h-full whitespace-pre-wrap break-words rounded-[14px] bg-surface p-5 font-mono text-[12.5px] leading-relaxed liquid:glass-rim">
          {text.text}
          {text.cut ? <span className="block pt-4 text-ink/45">Showing the start of this file.</span> : null}
        </pre>
      ) : null}
      <Loading shown={text === undefined} />
    </div>
  )
}

/** Fits like a photo: as big as the stage allows at its own shape, never past its own size. */
function Video({ entry }: { entry: ViewerEntry }) {
  const [loaded, setLoaded] = useState(false)
  const [failed, setFailed] = useState(false)
  if (failed) return <NoPreview entry={entry} label="Could not play this video" />
  return (
    <div className="relative flex h-full w-full items-center justify-center">
      {entry.thumb && !loaded ? <img src={entry.thumb} alt="" draggable={false} className="absolute max-h-full max-w-full object-contain" style={{ height: '100%' }} /> : null}
      <video
        data-stage
        src={itemUrl(entry.item)}
        controls
        autoPlay
        playsInline
        onLoadedData={() => setLoaded(true)}
        onError={() => setFailed(true)}
        className="relative max-h-full max-w-full rounded-[14px] object-contain"
        style={{ opacity: loaded ? 1 : 0 }}
      />
      <Loading shown={!loaded} />
    </div>
  )
}

function NoPreview({ entry, label = 'No preview' }: { entry: ViewerEntry; label?: string }) {
  const [opening, setOpening] = useState(false)
  const toast = useToast()
  const open = async () => {
    setOpening(true)
    const ok = await calm.invoke('itemOpen', entry.item)
    setOpening(false)
    if (!ok) toast('Could not open that')
  }
  return (
    <div className="absolute inset-0 flex flex-col items-center justify-center gap-3 text-center">
      <Icon icon={File01Icon} size={56} className="text-ink/40" strokeWidth={1.2} />
      <div className="text-[15px]">{label}</div>
      <Pill onClick={() => void open()} disabled={opening}>
        {opening ? 'Getting it' : 'Open on computer'}
      </Pill>
    </div>
  )
}
