import { Download04Icon } from '@hugeicons/core-free-icons'
import { AnimatePresence } from 'motion/react'
import { startTransition, useEffect, useMemo, useRef, useState } from 'react'
import type { PhoneItem } from '../../shared/bridge'
import { imageUrl } from '../../shared/items'
import type { Photo } from '../../shared/protocol'
import { calm, clock, useHasFeature, useRequest, useSnapshotPart } from '../lib/calm'
import { useSaveLabel } from '../lib/savefolder'
import { useRetry } from '../lib/retry'
import { bytesLabel, durationLabel } from '../lib/format'
import { ContextMenu, ContextMenuContent, ContextMenuTrigger } from '../ui/ContextMenu'
import { ItemMenuItems } from '../ui/ItemMenu'
import { phoneErrorWords } from '../../shared/phoneerrors'
import { AwayNote, Empty, Page, PhoneImage, Pill, RoundButton, Skeleton, useToast } from '../ui/kit'
import { Viewer, type ViewerEntry } from '../ui/Viewer'

const FIRST_TILES = 24

const itemOf = (photo: Photo): PhoneItem => ({ kind: photo.kind === 'video' ? 'video' : 'photo', id: photo.id, name: photo.name })
const previewOf = (photo: Photo) => (photo.kind === 'video' ? 'video' : 'image')

export function Photos() {
  const connected = useSnapshotPart((s) => !!s.phone?.connected)
  const phoneId = useSnapshotPart((s) => s.phone?.id)
  const has = useHasFeature('photos')
  const away = !connected
  const [limit, setLimit] = useState(60)
  const [open, setOpen] = useState<number | null>(null)
  const [menuFor, setMenuFor] = useState<Photo | null>(null)
  // Thumbnails come from the disk cache, so asking for the list again only brings over photos taken since.
  const [fresh, reload] = useRequest('photos.recent', has || away ? { limit } : null)
  const phoneName = useSnapshotPart((s) => s.phone?.name || 'The phone')
  // "Show more" asks again with a bigger limit; the shorter list stays up until that answers.
  const last = useRef({ phoneId, load: fresh })
  if (fresh.state !== 'loading' || last.current.phoneId !== phoneId) last.current = { phoneId, load: fresh }
  const photos = last.current.load
  const again = useRetry(photos, reload)
  const list = photos.state === 'ready' ? photos.data.photos : []
  const entries = useMemo<ViewerEntry[]>(
    () =>
      list.map((photo) => ({
        key: photo.id,
        item: itemOf(photo),
        preview: previewOf(photo),
        detail: [clock(photo.time), photo.kind === 'video' ? durationLabel(photo.duration ?? 0) : null, bytesLabel(photo.size)].filter(Boolean).join(', '),
        thumb: phoneId ? imageUrl('photo', phoneId, photo.id) : undefined,
      })),
    [list, phoneId],
  )
  // The first screenful mounts with the page; the rest follows a frame later, so switching here stays smooth.
  const [shown, setShown] = useState(FIRST_TILES)
  useEffect(() => {
    const frame = requestAnimationFrame(() => startTransition(() => setShown(Infinity)))
    return () => cancelAnimationFrame(frame)
  }, [])
  if (away && photos.state !== 'ready') return <Page title="Photos"><AwayNote /></Page>
  if (!has && !away) {
    return (
      <Page title="Photos">
        <Empty
          title="Photos are off on the phone"
          body="To see photos here, turn on Photos in CalmOS on the phone, under Settings > Computers. Then tap this computer there and check that Photos and videos is on."
        />
      </Page>
    )
  }
  if (photos.state === 'error') {
    return (
      <Page title="Photos">
        <Empty
          title={photos.code === 'denied' ? 'Photos are not shared' : 'Could not load photos'}
          body={photos.code === 'denied' ? 'Allow photos for CalmOS on the phone.' : phoneErrorWords(photos.code, photos.message, 'photos.recent', phoneName).text}
          action={<Pill onClick={again.retry} disabled={again.waiting}>{again.waiting ? 'Trying again…' : 'Try again'}</Pill>}
        />
      </Page>
    )
  }
  return (
    <>
      <Page title="Photos" wide trailing={<span className="pb-1.5 text-[13px] text-muted">Drag a photo into any app</span>}>
        {away ? <AwayNote /> : null}
        {photos.state === 'loading' ? <Skeleton kind="tiles" count={12} /> : null}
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
              {list.slice(0, shown).map((photo, index) => (
                <Tile key={photo.id} photo={photo} onOpen={() => setOpen(index)} />
              ))}
            </div>
          </ContextMenuTrigger>
          <ContextMenuContent>{menuFor ? <ItemMenuItems item={itemOf(menuFor)} preview={previewOf(menuFor)} /> : null}</ContextMenuContent>
        </ContextMenu>
        {list.length >= limit && !away ? (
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
  const folder = useSaveLabel()
  const [ready, setReady] = useState(false)
  const item = itemOf(photo)
  const video = photo.kind === 'video'

  // The full photo has to be on disk before a drag starts, so fetch it as soon as the pointer arrives.
  // Videos can be big, so they come over only once someone drags one.
  const prefetch = () => {
    if (ready || video) return
    void calm.invoke('itemPrefetch', item).then(setReady)
  }

  const save = async () => {
    if (video) toast('Saving the video')
    toast((await calm.invoke('itemSave', item)) ? `Saved to ${folder}` : `Could not save that ${video ? 'video' : 'photo'}`)
  }

  return (
    <div
      className="tile group relative aspect-square cursor-zoom-in overflow-hidden rounded-[14px]"
      title={`${photo.name}, ${bytesLabel(photo.size)}, ${clock(photo.time)}`}
      data-photo={photo.id}
      onMouseEnter={prefetch}
      onClick={onOpen}
      draggable
      onDragStart={(e) => {
        e.preventDefault()
        void calm.invoke('itemDrag', [item]).then((dragged) => {
          if (!dragged) toast(`Getting the full ${video ? 'video' : 'photo'}, try again in a moment`)
        })
      }}
    >
      <PhoneImage kind="photo" id={photo.id} className="h-full w-full" />
      {video ? (
        <span className="pointer-events-none absolute bottom-1.5 left-1.5 rounded-full bg-black/55 px-2 py-[3px] text-[11.5px] font-medium leading-none tabular-nums text-white">
          {durationLabel(photo.duration ?? 0)}
        </span>
      ) : null}
      <div className="absolute bottom-1.5 right-1.5 opacity-0 transition-opacity group-hover:opacity-100" onClick={(e) => e.stopPropagation()}>
        <RoundButton icon={Download04Icon} label={`Save to ${folder}`} size={32} onClick={() => void save()} />
      </div>
    </div>
  )
}
