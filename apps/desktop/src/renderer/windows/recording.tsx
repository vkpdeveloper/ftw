import { type RefObject, useCallback, useEffect, useRef, useState } from 'react'
import { turnedSize, type Turn } from '../../shared/mirrorframe'
import { formatElapsed, pickRecordingType } from '../../shared/recording'
import { calm, usePush } from '../lib/calm'
import { ScreenRecorder } from '../lib/recorder'
import { Tooltip, TooltipContent, TooltipTrigger } from '../ui/Tooltip'
import './recording.css'

const MAC = navigator.platform.toLowerCase().includes('mac')

/** How long "Saved to Downloads/CalmOS" stays. */
const SAVED_MS = 6000

export interface Recording {
  /** Recording now. */
  on: boolean
  /** How long it has run, in ms. */
  elapsed: number
  /** The folder the last recording was saved to, while its note shows. */
  saved: string | null
  toggle: () => void
  /** Each picture as the window draws it; stable, for the decoder. */
  frame: (source: HTMLCanvasElement) => void
  /** The phone's sound, for the next recording to carry; null for none. */
  addAudio: (track: MediaStreamTrack | null) => void
  /** Shows the last recording in its folder. */
  show: () => void
}

/**
 * Recording the phone screen window's picture to a video: started and stopped
 * from the options menu, Cmd or Ctrl+Shift+R, or the timer above the phone.
 * It stops and is saved by itself when the share ends or the window closes.
 */
export function useRecording(canvas: RefObject<HTMLCanvasElement | null>, live: boolean, turn: Turn, say: (text: string) => void): Recording {
  const rec = useRef<ScreenRecorder | null>(null)
  /** Starting or stopping: one at a time. */
  const busy = useRef(false)
  const audio = useRef<MediaStreamTrack | null>(null)
  const latest = useRef({ live, turn, say })
  latest.current = { live, turn, say }
  const [startedAt, setStartedAt] = useState<number | null>(null)
  const [now, setNow] = useState(() => Date.now())
  const [saved, setSaved] = useState<string | null>(null)

  /** Stops and saves. [closing]: the window is going, so main says it was saved instead. */
  const finish = async (closing: boolean) => {
    const r = rec.current
    if (!r) return
    rec.current = null
    setStartedAt(null)
    busy.current = true
    try {
      await r.stop()
      const folder = await calm.invoke('mirrorRecordEnd', r.healthy, closing).catch(() => null)
      if (closing) return
      if (folder) setSaved(folder)
      else latest.current.say('The recording could not be saved.')
    } finally {
      busy.current = false
    }
  }

  const start = async () => {
    const el = canvas.current
    if (rec.current || busy.current || !latest.current.live || !el || el.width < 2 || el.height < 2) return
    const sound = audio.current?.readyState === 'live' ? audio.current : null
    const type = typeof MediaRecorder === 'undefined' ? null : pickRecordingType((mime) => MediaRecorder.isTypeSupported(mime), sound !== null)
    if (!type) return latest.current.say('Video recording is not available on this computer.')
    busy.current = true
    try {
      if (!(await calm.invoke('mirrorRecord', type.ext).catch(() => false))) return latest.current.say('The recording could not start.')
      const { live, turn } = latest.current
      let r: ScreenRecorder
      try {
        if (!live) throw new Error('Not live')
        r = new ScreenRecorder(
          turnedSize({ width: el.width, height: el.height }, turn),
          type,
          { chunk: (bytes) => calm.invoke('mirrorRecordChunk', bytes) },
          () => void finish(false),
          sound,
        )
      } catch {
        await calm.invoke('mirrorRecordEnd', false, false).catch(() => null)
        if (live) latest.current.say('The recording could not start.')
        return
      }
      r.draw(el, turn)
      rec.current = r
      setSaved(null)
      setNow(Date.now())
      setStartedAt(r.startedAt)
    } finally {
      busy.current = false
    }
  }

  const toggle = () => void (rec.current ? finish(false) : start())
  const toggleRef = useRef(toggle)
  toggleRef.current = toggle

  usePush((event) => {
    if (event.type !== 'mirrorDo') return
    if (event.what === 'record') toggle()
    else if (event.what === 'leave') void finish(true)
  })

  // The share ended: what was recorded is saved.
  useEffect(() => {
    if (!live) void finish(false)
  }, [live])

  // Cmd or Ctrl+Shift+R starts or stops.
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      const command = MAC ? e.metaKey : e.ctrlKey && !e.metaKey
      if (command && e.shiftKey && !e.altKey && e.key.toLowerCase() === 'r') {
        e.preventDefault()
        if (!e.repeat) toggleRef.current()
      }
    }
    window.addEventListener('keydown', onKey)
    return () => window.removeEventListener('keydown', onKey)
  }, [])

  // The timer, while recording.
  useEffect(() => {
    if (startedAt === null) return
    const timer = setInterval(() => setNow(Date.now()), 500)
    return () => clearInterval(timer)
  }, [startedAt])

  useEffect(() => {
    if (!saved) return
    const timer = setTimeout(() => setSaved(null), SAVED_MS)
    return () => clearTimeout(timer)
  }, [saved])

  const frame = useCallback((source: HTMLCanvasElement) => rec.current?.draw(source, latest.current.turn), [])
  const addAudio = useCallback((track: MediaStreamTrack | null) => {
    audio.current = track
  }, [])

  return {
    on: startedAt !== null,
    elapsed: startedAt === null ? 0 : now - startedAt,
    saved,
    toggle,
    frame,
    addAudio,
    show: () => {
      setSaved(null)
      void calm.invoke('mirrorRecordShow')
    },
  }
}

/** Recording, outside the screen at all times: a red dot and the time; a click stops it. */
export function RecordBadge({ elapsed, onStop }: { elapsed: number; onStop: () => void }) {
  const time = formatElapsed(elapsed)
  return (
    <Tooltip>
      <TooltipTrigger asChild>
        <button type="button" className="mf-rec" aria-label={`Recording, ${time}. Stop recording`} onClick={onStop}>
          <span className="mf-rec-dot" aria-hidden />
          <span className="mf-rec-time">{time}</span>
        </button>
      </TooltipTrigger>
      <TooltipContent side="bottom">Stop recording</TooltipContent>
    </Tooltip>
  )
}

/** "Saved to Downloads/CalmOS", with a way to see it. */
export function SavedNote({ folder, top, onShow }: { folder: string; top: number; onShow: () => void }) {
  return (
    <div className="mf-saved" style={{ top }} role="status" aria-live="polite">
      <span>Saved to {folder}</span>
      <button type="button" className="mf-saved-show" onClick={onShow}>
        Show
      </button>
    </div>
  )
}
