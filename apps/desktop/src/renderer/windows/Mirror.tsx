import { useEffect, useRef, useState } from 'react'
import { AccessUnitAssembler, avcCodecString, parameterSets } from '../../shared/video'
import { calm, request, RequestError, usePush } from '../lib/calm'

// One window, one capture: StrictMode's second effect run must not ask the phone twice.
let starting: ReturnType<typeof request<'screen.start'>> | null = null

type Stage = { kind: 'asking' } | { kind: 'live' } | { kind: 'ended'; message: string }

/** View-only phone screen: H.264 access units from the phone, decoded with WebCodecs. */
export function Mirror() {
  const canvas = useRef<HTMLCanvasElement>(null)
  const [stage, setStage] = useState<Stage>({ kind: 'asking' })
  const decoder = useRef<VideoDecoder | null>(null)
  const assembler = useRef(new AccessUnitAssembler())
  const config = useRef<Uint8Array | null>(null)
  const waitingForKey = useRef(true)

  useEffect(() => {
    document.title = 'Phone screen'
    let alive = true
    starting ??= request('screen.start', { maxSize: 1280 })
    starting
      .then((started) => {
        if (!alive) return
        const el = canvas.current
        if (el) {
          el.width = started.width
          el.height = started.height
        }
        void calm.invoke('resizeMirror', started.width, started.height)
        setStage({ kind: 'live' })
      })
      .catch((e: unknown) => {
        if (!alive) return
        setStage({
          kind: 'ended',
          message: e instanceof RequestError && e.code === 'denied' ? 'The phone said no. Allow screen sharing on the phone to watch it here.' : 'The phone could not share its screen.',
        })
      })
    return () => {
      alive = false
      decoder.current?.close()
    }
  }, [])

  const ensureDecoder = (codec: string) => {
    if (decoder.current && decoder.current.state !== 'closed') return decoder.current
    const ctx = canvas.current?.getContext('2d')
    const d = new VideoDecoder({
      output: (frame) => {
        const el = canvas.current
        if (el && ctx) {
          if (el.width !== frame.displayWidth || el.height !== frame.displayHeight) {
            el.width = frame.displayWidth
            el.height = frame.displayHeight
          }
          ctx.drawImage(frame, 0, 0)
        }
        frame.close()
      },
      error: () => {
        // A broken frame: drop the decoder and wait for the next key frame.
        decoder.current = null
        waitingForKey.current = true
      },
    })
    // No description: the stream is Annex-B, with SPS/PPS sent in band before key frames.
    d.configure({ codec, optimizeForLatency: true })
    decoder.current = d
    return d
  }

  usePush((event) => {
    if (event.type === 'videoStop') {
      setStage({ kind: 'ended', message: 'Sharing stopped on the phone.' })
      return
    }
    if (event.type !== 'video') return
    for (const unit of assembler.current.push(event.chunk)) {
      if (unit.config) {
        config.current = parameterSets(unit.data) ?? config.current
        if (!unit.key) continue
      }
      if (!config.current) continue
      if (waitingForKey.current && !unit.key) continue
      const codec = avcCodecString(config.current)
      if (!codec) continue
      const d = ensureDecoder(codec)
      let data = unit.data
      if (unit.key && !unit.config) {
        data = new Uint8Array(config.current.length + unit.data.length)
        data.set(config.current)
        data.set(unit.data, config.current.length)
      }
      waitingForKey.current = false
      // Drop frames when the decoder falls behind instead of building latency.
      if (d.decodeQueueSize > 6 && !unit.key) continue
      d.decode(new EncodedVideoChunk({ type: unit.key ? 'key' : 'delta', timestamp: unit.ptsUs, data }))
    }
  })

  return (
    <div className="relative grid h-full place-items-center bg-black">
      <canvas ref={canvas} className={`max-h-full max-w-full ${stage.kind === 'live' ? '' : 'opacity-0'}`} />
      {stage.kind !== 'live' ? (
        <div className="absolute inset-0 grid place-items-center px-8 text-center text-[14.5px] leading-relaxed text-white/70">
          {stage.kind === 'asking' ? 'Allow screen sharing on the phone' : stage.message}
        </div>
      ) : null}
    </div>
  )
}
