import { CameraRotated01Icon, FlashlightIcon } from '@hugeicons/core-free-icons'
import { useEffect, useRef, useState } from 'react'
import type { RequestOutcome, VirtualCameraStatus } from '../../shared/bridge'
import type { CameraState } from '../../shared/protocol'
import { AccessUnitAssembler, avcCodecString, KeyFrameAsker, parameterSets } from '../../shared/video'
import { lowDelayAnnexB } from '../../shared/lowdelay'
import { calm, request, usePush } from '../lib/calm'
import { Pill, RoundButton, Switch } from '../ui/kit'

// One window, one camera: StrictMode's second effect run must not ask the phone twice.
let starting: Promise<RequestOutcome<'camera.start'>> | null = null

type Stage = { kind: 'asking' } | { kind: 'live' } | { kind: 'ended'; message: string; again: boolean }

function endedMessage(outcome: { code: string; msg: string }): string {
  // The phone's own sentences say what happened there.
  if (outcome.code === 'denied' || outcome.code === 'busy' || outcome.code === 'unsupported') return outcome.msg
  if (outcome.msg === 'Phone is not connected') return 'The phone is not connected.'
  return 'The phone could not start its camera.'
}

/**
 * The phone camera, live: H.264 from the phone decoded with WebCodecs, turned
 * upright, and mirrored for the front camera like a selfie view. Meeting apps
 * get it through the loopback camera where the computer allows that.
 */
export function PhoneCamera() {
  const canvas = useRef<HTMLCanvasElement>(null)
  const [stage, setStage] = useState<Stage>({ kind: 'asking' })
  const [camera, setCamera] = useState<CameraState | null>(null)
  const [attempt, setAttempt] = useState(0)
  const state = useRef<CameraState | null>(null)
  const decoder = useRef<VideoDecoder | null>(null)
  const assembler = useRef(new AccessUnitAssembler())
  const config = useRef<Uint8Array | null>(null)
  const waitingForKey = useRef(true)
  /** Key frames go in with an SPS that says no frame waits to be reordered; off if a decoder fails on it before its first frame. */
  const lowDelay = useRef(true)
  /** Newer phones send a key frame when asked; older ones are waited for. */
  const keys = useRef<KeyFrameAsker | null>(null)

  const update = (next: CameraState) => {
    state.current = next
    setCamera(next)
  }

  useEffect(() => {
    document.title = 'Phone camera'
    let alive = true
    starting ??= calm.invoke('cameraLive', { facing: 'back', maxSize: 1280 })
    void starting.then((outcome) => {
      if (!alive) return
      starting = null
      if (!outcome.ok) {
        setStage({ kind: 'ended', message: endedMessage(outcome), again: outcome.code !== 'unsupported' })
        return
      }
      update(outcome.data)
      keys.current = outcome.data.keyFrames === true ? new KeyFrameAsker(() => void request('camera.key', {}).catch(() => {})) : null
      setStage({ kind: 'live' })
    })
    return () => {
      alive = false
      decoder.current?.close()
      decoder.current = null
    }
  }, [attempt])

  const ensureDecoder = (codec: string) => {
    if (decoder.current && decoder.current.state !== 'closed') return decoder.current
    const ctx = canvas.current?.getContext('2d', { desynchronized: true, alpha: false })
    let shown = false
    const d = new VideoDecoder({
      output: (frame) => {
        shown = true
        const el = canvas.current
        if (el && ctx) {
          const rotation = state.current?.rotation ?? 0
          const mirror = state.current?.facing === 'front'
          const sw = frame.displayWidth
          const sh = frame.displayHeight
          const turned = rotation === 90 || rotation === 270
          const w = turned ? sh : sw
          const h = turned ? sw : sh
          if (el.width !== w || el.height !== h) {
            el.width = w
            el.height = h
          }
          // Rotate the sensor picture upright, then flip it for the front camera.
          ctx.setTransform(1, 0, 0, 1, 0, 0)
          ctx.translate(w / 2, h / 2)
          if (mirror) ctx.scale(-1, 1)
          ctx.rotate((rotation * Math.PI) / 180)
          ctx.drawImage(frame, -sw / 2, -sh / 2)
        }
        frame.close()
      },
      error: () => {
        // Failed before showing anything: go on with the phone's own SPS, untouched.
        if (!shown) lowDelay.current = false
        decoder.current = null
        waitingForKey.current = true
        keys.current?.ask()
      },
    })
    d.configure({ codec, optimizeForLatency: true })
    decoder.current = d
    return d
  }

  usePush((event) => {
    if (event.type === 'cameraState') {
      update(event.state)
      return
    }
    if (event.type === 'videoStop') {
      setStage((s) => (s.kind === 'live' ? { kind: 'ended', message: 'The camera stopped on the phone.', again: true } : s))
      return
    }
    if (event.type !== 'video') return
    for (const unit of assembler.current.push(event.chunk)) {
      if (unit.config) {
        config.current = parameterSets(unit.data) ?? config.current
        if (!unit.key) continue
      }
      if (!config.current) continue
      if (waitingForKey.current && !unit.key) {
        keys.current?.ask()
        continue
      }
      const codec = avcCodecString(config.current)
      if (!codec) continue
      const d = ensureDecoder(codec)
      // Behind: skip to a key frame instead of building latency; a skipped delta would smear the picture until then.
      if (d.decodeQueueSize > 6 && !unit.key) {
        waitingForKey.current = true
        keys.current?.ask()
        continue
      }
      let data = unit.data
      if (unit.key && !unit.config) {
        data = new Uint8Array(config.current.length + unit.data.length)
        data.set(config.current)
        data.set(unit.data, config.current.length)
      }
      // No frame waits to be reordered, so the decoder shows each one at once.
      if (unit.key && lowDelay.current) data = lowDelayAnnexB(data)
      waitingForKey.current = false
      d.decode(new EncodedVideoChunk({ type: unit.key ? 'key' : 'delta', timestamp: unit.ptsUs, data }))
    }
  })

  const again = () => {
    assembler.current = new AccessUnitAssembler()
    config.current = null
    waitingForKey.current = true
    setStage({ kind: 'asking' })
    setAttempt((n) => n + 1)
  }

  const change = (params: { facing?: 'back' | 'front'; torch?: boolean }) => {
    void request('camera.set', params).then(update, () => {})
  }

  return (
    <div className="relative h-full bg-black">
      <canvas ref={canvas} className={`h-full w-full object-contain ${stage.kind === 'live' ? '' : 'opacity-0'}`} />
      {stage.kind !== 'live' ? (
        <div className="absolute inset-0 grid place-items-center px-8 text-center text-[14.5px] leading-relaxed text-white/70">
          <div className="flex flex-col items-center gap-4">
            <p>{stage.kind === 'asking' ? 'Tap Start on the phone to use its camera here' : stage.message}</p>
            {stage.kind === 'ended' && stage.again ? <Pill onClick={again}>Try again</Pill> : null}
          </div>
        </div>
      ) : null}
      {stage.kind === 'live' && camera ? (
        <div className="absolute inset-x-0 bottom-0 flex items-center justify-center gap-2 p-4">
          {camera.canSwitch ? (
            <RoundButton icon={CameraRotated01Icon} label={camera.facing === 'front' ? 'Use the back camera' : 'Use the front camera'} onClick={() => change({ facing: camera.facing === 'front' ? 'back' : 'front' })} />
          ) : null}
          {camera.hasTorch ? <RoundButton icon={FlashlightIcon} label={camera.torch ? 'Turn the light off' : 'Turn the light on'} active={camera.torch} onClick={() => change({ torch: !camera.torch })} /> : null}
          <MeetingApps />
        </div>
      ) : null}
    </div>
  )
}

/** The switch that offers the live camera to meeting apps, and why it can't where it can't. */
function MeetingApps() {
  const [open, setOpen] = useState(false)
  const [on, setOn] = useState(false)
  const [status, setStatus] = useState<VirtualCameraStatus | null>(null)
  const [error, setError] = useState<string | null>(null)

  const check = () => void calm.invoke('virtualCameraStatus').then(setStatus, () => {})
  useEffect(check, [])

  usePush((event) => {
    if (event.type !== 'virtualCamera') return
    setOn(event.on)
    setError(event.error ?? null)
  })

  const toggle = async (next: boolean) => {
    setError(null)
    const result = await calm.invoke('virtualCamera', next)
    setOn(result.on)
    if (result.error) setError(result.error)
  }

  return (
    <div className="relative">
      <Pill
        active={on}
        onClick={() => {
          setOpen((o) => !o)
          check()
        }}
      >
        {on ? 'In meeting apps' : 'Meeting apps'}
      </Pill>
      {open && status ? (
        <div className="absolute bottom-12 right-0 w-[320px] rounded-[20px] bg-bg p-4 text-[13.5px] leading-relaxed text-ink shadow-lg liquid:glass-panel">
          {!status.supported ? (
            <p className="text-ink/70">{status.reason}</p>
          ) : (
            <div className="flex flex-col gap-3">
              <div className="flex items-center gap-3">
                <p className="flex-1">{status.device ? `Show as "${status.device}" in meeting apps` : 'Show in meeting apps'}</p>
                <Switch checked={on} label="Use in meeting apps" onChange={(next) => void toggle(next)} />
              </div>
              {status.ready ? null : (
                <ul className="flex flex-col gap-1 text-ink/70">
                  {status.checks.map((c) => (
                    <li key={c.label}>
                      {c.ok ? '✓' : '✗'} {c.label}
                      {c.detail ? `: ${c.detail}` : ''}
                    </li>
                  ))}
                </ul>
              )}
              {status.setup ? <code className="block select-text break-all rounded-[12px] bg-surface p-2 text-[12px]">{status.setup}</code> : null}
              {error ? <p className="text-ink/70">{error}</p> : null}
            </div>
          )}
        </div>
      ) : null}
    </div>
  )
}
