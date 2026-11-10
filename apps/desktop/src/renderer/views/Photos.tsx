import { Download04Icon } from '@hugeicons/core-free-icons'
import { AnimatePresence } from 'motion/react'
import { useEffect, useMemo, useRef, useState } from 'react'
import type { PhoneItem } from '../../shared/bridge'
import { previewOf } from '../../shared/items'
import type { Photo } from '../../shared/protocol'
import { calm, clock, request, useHasFeature, useRequest, useSnapshot } from '../lib/calm'
import { bytesLabel } from '../lib/format'
import { ContextMenu, ContextMenuContent, ContextMenuTrigger } from '../ui/ContextMenu'
import { ItemMenuItems } from '../ui/ItemMenu'
import { Empty, Page, Pill, RoundButton, Rise, useToast } from '../ui/kit'
import { Viewer, type ViewerEntry } from '../ui/Viewer'

const thumbs = new Map<string, Promise<string | null>>()
function thumb(id: string) {
  let job = thumbs.get(id)
  if (!job) {
    job = request('photos.thumb', { photoId: id })
      .then((r) => `data:image/jpeg;base64,${r.data}`)
      .catch(() => {
        thumbs.delete(id)
        return null
      })
    thumbs.set(id, job)
  }
  return job
}

const itemOf = (photo: Photo): PhoneItem => ({ kind: 'photo', id: photo.id, name: photo.name })

export function Photos() {
  const phone = useSnapshot().phone
  const has = useHasFeature('photos')
  const [limit, setLimit] = useState(60)
  const [open, setOpen] = useState<number | null>(null)
  const [menuFor, setMenuFor] = useState<Photo | null>(null)
  const [fresh] = useRequest('photos.recent', has ? { limit } : null)
  // "Show more" asks again with a bigger limit; the shorter list stays up until that answers.
  const last = useRef({ phoneId: phone?.id, load: fresh })
  if (fresh.state !== 'loading' || last.current.phoneId !== phone?.id) last.current = { phoneId: phone?.id, load: fresh }
  const photos = last.current.load
  const list = photos.state === 'ready' ? photos.data.photos : []
  const entries = useMemo<ViewerEntry[]>(
    () =>
      list.map((photo) => ({
        key: photo.id,
        item: itemOf(photo),
        preview: previewOf(photo.name) === 'video' ? 'video' : 'image',
        detail: `${clock(photo.time)}, ${bytesLabel(photo.size)}`,
        thumb: thumb(photo.id),
      })),
    [list],
  )
  if (!phone?.connected) return <Page title="Photos"><Empty title="Your phone is away" /></Page>
  if (!has) return <Page title="Photos"><Empty title="Photos are off on the phone" /></Page>
  if (photos.state === 'error') {
    return (
      <Page title="Photos">
        <Empty title={photos.code === 'denied' ? 'Photos are not shared' : 'Could not load photos'} body={photos.code === 'denied' ? 'Allow photos for CalmOS on the phone.' : photos.message} />
      </Page>
    )
  }
  return (
    <>
      <Page title="Photos" wide trailing={<span className="pb-1.5 text-[13px] text-ink/45">Drag a photo into any app</span>}>
        {photos.state === 'ready' && !list.length ? <Empty title="No recent photos" /> : null}
        <ContextMenu>
          <ContextMenuTrigger
            asChild
            onContextMenu={(e) => {
              const id = (e.target as HTMLElement).closest<HTMLElement>('[data-photo]')?.dataset.photo
              const photo = list.find((p) => p.id === id)
              if (photo) setMenuFor(photo)
              else e.preventDefault()
            }}
          >
            <div className="grid grid-cols-[repeat(auto-fill,minmax(150px,1fr))] gap-2 pt-2">
              {list.map((photo, index) => (
                <Rise key={photo.id} index={index}>
                  <Tile photo={photo} onOpen={() => setOpen(index)} />
                </Rise>
              ))}
            </div>
          </ContextMenuTrigger>
          <ContextMenuContent>{menuFor ? <ItemMenuItems item={itemOf(menuFor)} preview={previewOf(menuFor.name) === 'video' ? 'video' : 'image'} /> : null}</ContextMenuContent>
        </ContextMenu>
        {list.length >= limit ? (
          <div className="flex justify-center pt-5">
            <Pill onClick={() => setLimit((n) => n + 60)}>Show more</Pill>
          </div>
        ) : null}
      </Page>
      <AnimatePresence>
        {open !== null && entries[open] ? <Viewer entries={entries} index={open} onIndex={setOpen} onClose={() => setOpen(null)} /> : null}
      </AnimatePresence>
    </>
  )
}

function Tile({ photo, onOpen }: { photo: Photo; onOpen: () => void }) {
  const toast = useToast()
  const [src, setSrc] = useState<string | null>(null)
  const [ready, setReady] = useState(false)
  const item = itemOf(photo)
  useEffect(() => {
    let alive = true
    void thumb(photo.id).then((s) => alive && setSrc(s))
    return () => {
      alive = false
    }
  }, [photo.id])

  // The full photo has to be on disk before a drag starts, so fetch it as soon as the pointer arrives.
  const prefetch = () => {
    if (ready) return
    void calm.invoke('itemPrefetch', item).then(setReady)
  }

  const save = async () => toast((await calm.invoke('itemSave', item)) ? 'Saved to Downloads' : 'Could not save that photo')

  return (
    <div
      className="group relative aspect-square cursor-zoom-in overflow-hidden rounded-[14px] bg-surface"
      title={`${photo.name}, ${bytesLabel(photo.size)}, ${clock(photo.time)}`}
      data-photo={photo.id}
      onMouseEnter={prefetch}
      onClick={onOpen}
      draggable
      onDragStart={(e) => {
        e.preventDefault()
        if (!ready) {
          toast('Getting the full photo, try again in a moment')
          prefetch()
          return
        }
        void calm.invoke('itemDrag', [item])
      }}
    >
      {src ? <img src={src} alt="" draggable={false} className="h-full w-full object-cover" /> : null}
      <div className="absolute bottom-1.5 right-1.5 opacity-0 transition-opacity group-hover:opacity-100" onClick={(e) => e.stopPropagation()}>
        <RoundButton icon={Download04Icon} label="Save to Downloads" size={32} onClick={() => void save()} />
      </div>
    </div>
  )
}
