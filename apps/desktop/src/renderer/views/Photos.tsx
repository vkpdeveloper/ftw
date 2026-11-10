import { Download04Icon } from '@hugeicons/core-free-icons'
import { useEffect, useState } from 'react'
import type { Photo } from '../../shared/protocol'
import { calm, clock, request, useHasFeature, useRequest, useSnapshot } from '../lib/calm'
import { bytesLabel } from '../lib/format'
import { Empty, Page, Pill, RoundButton, Rise, useToast } from '../ui/kit'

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

export function Photos() {
  const phone = useSnapshot().phone
  const has = useHasFeature('photos')
  const [limit, setLimit] = useState(60)
  const [photos] = useRequest('photos.recent', has ? { limit } : null)
  if (!phone?.connected) return <Page title="Photos"><Empty title="Your phone is away" /></Page>
  if (!has) return <Page title="Photos"><Empty title="Photos are off on the phone" /></Page>
  if (photos.state === 'error') {
    return (
      <Page title="Photos">
        <Empty title={photos.code === 'denied' ? 'Photos are not shared' : 'Could not load photos'} body={photos.code === 'denied' ? 'Allow photos for CalmOS on the phone.' : photos.message} />
      </Page>
    )
  }
  const list = photos.state === 'ready' ? photos.data.photos : []
  return (
    <Page title="Photos" wide trailing={<span className="pb-1.5 text-[13px] text-ink/45">Drag a photo into any app</span>}>
      {photos.state === 'ready' && !list.length ? <Empty title="No recent photos" /> : null}
      <div className="grid grid-cols-[repeat(auto-fill,minmax(150px,1fr))] gap-2 pt-2">
        {list.map((photo, index) => (
          <Rise key={photo.id} index={index}>
            <Tile photo={photo} />
          </Rise>
        ))}
      </div>
      {list.length >= limit ? (
        <div className="flex justify-center pt-5">
          <Pill onClick={() => setLimit((n) => n + 60)}>Show more</Pill>
        </div>
      ) : null}
    </Page>
  )
}

function Tile({ photo }: { photo: Photo }) {
  const toast = useToast()
  const [src, setSrc] = useState<string | null>(null)
  const [ready, setReady] = useState(false)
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
    void calm.invoke('photoPrefetch', photo.id).then(setReady)
  }

  return (
    <div
      className="group relative aspect-square overflow-hidden rounded-[14px] bg-surface"
      title={`${photo.name}, ${bytesLabel(photo.size)}, ${clock(photo.time)}`}
      onMouseEnter={prefetch}
      draggable
      onDragStart={(e) => {
        e.preventDefault()
        if (!ready) {
          toast('Getting the full photo, try again in a moment')
          prefetch()
          return
        }
        void calm.invoke('photoDrag', photo.id)
      }}
    >
      {src ? <img src={src} alt="" draggable={false} className="h-full w-full object-cover" /> : null}
      <div className="absolute bottom-1.5 right-1.5 opacity-0 transition-opacity group-hover:opacity-100">
        <RoundButton
          icon={Download04Icon}
          label="Save to Downloads"
          size={32}
          onClick={() => void calm.invoke('photoSave', photo.id)}
        />
      </div>
    </div>
  )
}
