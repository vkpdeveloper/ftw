import { Alert02Icon, ImageDownload02Icon, Upload04Icon } from '@hugeicons/core-free-icons'
import { type CSSProperties, type DragEvent, type HTMLAttributes, type PointerEvent, useEffect, useRef, useState } from 'react'
import {
  carriesFiles,
  draggedFar,
  dropResultLine,
  dropShare,
  dropVerdict,
  ownShotDrop,
  sendingNote,
  startsShotDrag,
  type DropVerdict,
} from '../../shared/mirrordrop'
import type { Turn } from '../../shared/mirrorframe'
import { calm, useSnapshotPart } from '../lib/calm'
import { Icon } from '../ui/kit'
import { Tooltip, TooltipContent, TooltipTrigger } from '../ui/Tooltip'
import './mirrordrop.css'

/** The picture as shown, turned as the window turns it, as PNG bytes. Null while there is nothing to take. */
export async function screenPng(el: HTMLCanvasElement | null, turn: Turn): Promise<Uint8Array | null> {
  if (!el || !el.width || !el.height) return null
  let source = el
  if (turn !== 0) {
    const out = document.createElement('canvas')
    const quarter = turn === 90 || turn === 270
    out.width = quarter ? el.height : el.width
    out.height = quarter ? el.width : el.height
    const ctx = out.getContext('2d')
    if (!ctx) return null
    ctx.translate(out.width / 2, out.height / 2)
    ctx.rotate((turn * Math.PI) / 180)
    ctx.drawImage(el, -el.width / 2, -el.height / 2)
    source = out
  }
  const blob = await new Promise<Blob | null>((resolve) => source.toBlob(resolve, 'image/png'))
  return blob ? new Uint8Array(await blob.arrayBuffer()) : null
}

/**
 * Files dragged over the window from the computer: an overlay on the screen
 * says where they go, or why they can't, and a drop sends them to the phone
 * with the usual file sending, with a note on the screen until it is done.
 * [ownDrag] is true while the window's own screenshot may be dragged out, so
 * it never comes back to the phone by mistake.
 */
export function useFileDrop(say: (text: string) => void, ownDrag: { current: boolean }) {
  const phone = useSnapshotPart((s) => s.phone)
  const transfers = useSnapshotPart((s) => s.transfers)
  const name = phone?.name
  const verdict = dropVerdict(phone ? { name, connected: phone.connected, files: phone.features.includes('files') } : null)
  const [over, setOver] = useState(false)
  const depth = useRef(0)
  const [batch, setBatch] = useState<{ paths: string[]; before: Set<string> } | null>(null)

  const leaveAll = () => {
    depth.current = 0
    setOver(false)
  }

  const send = (paths: string[]) => {
    if (!paths.length) return
    setBatch({ paths, before: new Set(transfers.map((t) => t.id)) })
    void calm
      .invoke('mirrorSendFiles', paths)
      .then(
        (result) => say(dropResultLine(result, name)),
        () => say('The files could not be sent'),
      )
      .finally(() => setBatch(null))
  }

  const zone: HTMLAttributes<HTMLDivElement> = {
    onDragEnter: (e: DragEvent) => {
      if (!carriesFiles(e.dataTransfer?.types) || ownDrag.current) return
      e.preventDefault()
      depth.current++
      setOver(true)
    },
    onDragOver: (e: DragEvent) => {
      if (!carriesFiles(e.dataTransfer?.types)) return
      // Always taken, so a file let go here is never opened by the window itself.
      e.preventDefault()
      e.dataTransfer.dropEffect = verdict.ok && !ownDrag.current ? 'copy' : 'none'
    },
    onDragLeave: () => {
      if (depth.current === 0) return
      depth.current = Math.max(0, depth.current - 1)
      if (depth.current === 0) setOver(false)
    },
    onDrop: (e: DragEvent) => {
      if (!carriesFiles(e.dataTransfer?.types)) return
      e.preventDefault()
      leaveAll()
      const dropped = [...e.dataTransfer.files]
      if (ownShotDrop(dropped.map((f) => f.name), ownDrag.current)) {
        ownDrag.current = false
        return
      }
      ownDrag.current = false
      if (!verdict.ok) return say(verdict.line)
      send(dropped.map((f) => calm.pathForFile(f)).filter(Boolean))
    },
  }

  // A drag that ends outside the window leaves no dragleave for the last child.
  useEffect(() => {
    if (!over) return
    const end = () => leaveAll()
    window.addEventListener('dragend', end)
    window.addEventListener('blur', end)
    return () => {
      window.removeEventListener('dragend', end)
      window.removeEventListener('blur', end)
    }
  }, [over])

  const share = batch ? dropShare(transfers, batch.paths, batch.before) : null
  const sending = batch ? sendingNote(batch.paths.length, share) : null
  return { zone, over: over ? verdict : null, sending, share }
}

/** Over the screen while files are dragged over the window. */
export function DropOverlay({ verdict }: { verdict: DropVerdict | null }) {
  if (!verdict) return null
  return (
    <div className="mfd-over" data-ok={verdict.ok} role="status" aria-live="polite">
      <div className="mfd-ring" aria-hidden />
      <div className="mfd-body">
        <span className="mfd-icon" aria-hidden>
          <Icon icon={verdict.ok ? Upload04Icon : Alert02Icon} size={22} strokeWidth={1.6} />
        </span>
        <p className="mfd-title">{verdict.title}</p>
        {verdict.ok ? null : <p className="mfd-line">{verdict.line}</p>}
      </div>
    </div>
  )
}

/** Files on their way: a small note at the foot of the screen with a hairline of progress. */
export function SendingNote({ text, share }: { text: string | null; share: number | null }) {
  if (!text) return null
  return (
    <div className="mfd-sending" role="status" aria-live="polite">
      <span>{text}</span>
      <i style={{ '--mfd-share': share ?? 0 } as CSSProperties} data-known={share !== null} aria-hidden />
    </div>
  )
}

/**
 * The screen dragged out as a PNG file: from the handle beside Options, or
 * from the screen itself, with Alt (Option on a Mac) held while controlling,
 * where a plain drag is a swipe. The picture is taken as the button goes
 * down, so the drag starts while it is still held.
 */
export function useShotDrag(take: () => Promise<Uint8Array | null>, live: boolean, controlling: boolean, say: (text: string) => void) {
  /** A press that may become a drag out; gone once the drag starts or the button is up. */
  const press = useRef<{ x: number; y: number; id: number; png: Promise<Uint8Array | null> } | null>(null)
  /** True from a drag out until the pointer is back over the window with no button down. */
  const out = useRef(false)

  const begin = (e: PointerEvent<HTMLElement>) => {
    press.current = { x: e.clientX, y: e.clientY, id: e.pointerId, png: take() }
    // A quick drag leaves the small handle at once; its moves still come here.
    e.currentTarget.setPointerCapture?.(e.pointerId)
  }

  const move = (e: PointerEvent<HTMLElement>): boolean => {
    const p = press.current
    if (!p || p.id !== e.pointerId) return false
    if ((e.buttons & 1) === 0) {
      // The button came up where the page never heard of it.
      press.current = null
      return false
    }
    if (draggedFar(p, { x: e.clientX, y: e.clientY })) {
      // The system drag takes the pointer from here; nothing more of this press reaches the page.
      press.current = null
      out.current = true
      void p.png.then(async (png) => {
        const ok = png ? await calm.invoke('mirrorDragShot', png) : false
        if (!ok) {
          out.current = false
          say('The screenshot could not be dragged out')
        }
      })
    }
    return true
  }

  const end = (e: PointerEvent<HTMLElement>): boolean => {
    const p = press.current
    if (!p || p.id !== e.pointerId) return false
    press.current = null
    return true
  }

  useEffect(() => {
    const back = (e: globalThis.PointerEvent) => {
      if (e.buttons === 0) out.current = false
    }
    window.addEventListener('pointermove', back)
    return () => window.removeEventListener('pointermove', back)
  }, [])

  /** On the screen, in the capture phase, so an Alt drag never reaches control as a swipe. */
  const screen: HTMLAttributes<HTMLDivElement> = !live
    ? {}
    : {
        onPointerDownCapture: (e) => {
          if (!startsShotDrag(e, controlling)) return
          if (controlling) {
            // Kept from control: an Alt drag is never a swipe on the phone.
            e.preventDefault()
            e.stopPropagation()
          }
          begin(e)
        },
        onPointerMoveCapture: (e) => {
          if (move(e) && controlling) e.stopPropagation()
        },
        onPointerUpCapture: (e) => {
          if (end(e) && controlling) e.stopPropagation()
        },
        onPointerCancelCapture: (e) => {
          end(e)
        },
      }

  const handle: HTMLAttributes<HTMLButtonElement> = {
    onPointerDown: (e) => {
      if (e.button !== 0 || !live) return
      begin(e)
    },
    onPointerMove: (e) => {
      move(e)
    },
    onPointerUp: (e) => {
      end(e)
    },
    onPointerCancel: (e) => {
      end(e)
    },
  }

  /** A click on the handle without a drag: false when it was a drag. */
  const wasClick = () => !out.current

  return { screen, handle, out, wasClick }
}

/** The chip beside Options: drag it out to drop the screen as a picture; a click saves one. */
export function DragHandle({ size, props, onClick }: { size: number; props: HTMLAttributes<HTMLButtonElement>; onClick: () => void }) {
  return (
    <Tooltip>
      <TooltipTrigger asChild>
        <button type="button" aria-label="Drag out a screenshot" className="mf-chip mfd-handle" style={{ width: size, height: size }} onClick={onClick} {...props}>
          <Icon icon={ImageDownload02Icon} size={Math.round(size * 0.52)} strokeWidth={1.8} />
        </button>
      </TooltipTrigger>
      <TooltipContent side="bottom">Drag out a screenshot, or click to save one</TooltipContent>
    </Tooltip>
  )
}
