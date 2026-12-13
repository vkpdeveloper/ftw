import {
  AiBrain01Icon,
  AlarmClockIcon,
  BatteryFullIcon,
  BluetoothIcon,
  BubbleChatIcon,
  Calculator01Icon,
  Call02Icon,
  CallMissed01Icon,
  Camera01Icon,
  CheckmarkCircle02Icon,
  Clipboard,
  Clock01Icon,
  ComputerPhoneSyncIcon,
  Contact01Icon,
  Copy01Icon,
  CropIcon,
  DocumentValidationIcon,
  File01Icon,
  FlashlightIcon,
  Folder01Icon,
  FootprintsIcon,
  GlobeIcon,
  Home01Icon,
  Image01Icon,
  Key01Icon,
  KeyboardIcon,
  Layers01Icon,
  Link01Icon,
  MailReply01Icon,
  Message01Icon,
  Money01Icon,
  Moon02Icon,
  MusicNote01Icon,
  Note01Icon,
  Notification03Icon,
  PinIcon,
  SlidersHorizontalIcon,
  SmartPhone01Icon,
  SquareLock01Icon,
  Target02Icon,
  TaskDone01Icon,
  Timer02Icon,
  UserCircleIcon,
  VibrateIcon,
  ViewOffIcon,
  VolumeHighIcon,
  Wifi01Icon,
} from '@hugeicons/core-free-icons'
import type { IconSvgElement } from '@hugeicons/react'
import { useHotkeyRecorder } from '@tanstack/react-hotkeys'
import { motion } from 'motion/react'
import { memo, useEffect, useLayoutEffect, useMemo, useRef, useState, type KeyboardEvent } from 'react'
import {
  barProviders,
  barQueryProviders,
  contactSubRows,
  emptyBarData,
  emptyRows,
  letterOf,
  lists,
  phoneFileRow,
  ponshiRow,
  type BarAction,
  type BarData,
  type BarEntry,
  type BarGlyph,
  type BarRow,
  type RowAction,
} from '../../shared/bar'
import { LatestAsk, mergeBelow } from '../../shared/barsearch'
import { timedAction, type BarTime, type BarTimeKind } from '../../shared/bartiming'
import type { HistoryItem } from '../../shared/history'
import { imageUrl } from '../../shared/items'
import { keyable } from '../../shared/barkeys'
import { Palette, prefixKey, remembered, type MemoryChange } from '../../shared/palette'
import type { AssistantAnswer } from '../../shared/protocol'
import { fold } from '../../shared/textmatch'
import { calm, request, RequestError, usePush } from '../lib/calm'
import { pathLabel, sinceLabel } from '../lib/format'
import { useAssistantStream } from '../lib/stream'
import { acceleratorFromHotkey, shortcutKeys } from '../lib/shortcut'
import { parseTaskLine, taskDay } from '../lib/taskLine'
import { Icon } from '../ui/kit'
import { Markdown } from '../ui/Markdown'

const MAC = document.documentElement.dataset.os === 'mac'
const MOD = MAC ? '⌘' : 'Ctrl+'
/** Rows on screen; the list is a fixed pool of these, filled from the ranked rows. */
const SLOTS = 9
/** Hidden for less than this, the bar comes back as it was left. */
const RESTORE_MS = 60_000
/** Notification history rows, searched in main once the local rows are on screen. */
const HISTORY_ROWS = 30
const HISTORY_WAIT_MS = 90
/** Phone files (full build): asked after this many characters and this pause, at most this many. */
const FILES_MIN_CHARS = 2
const FILES_WAIT_MS = 120
const FILES_ROWS = 20
const ASSISTANT_OFF = 'Turn on Assistant and chats for this computer in CalmOS on the phone.'

const GLYPHS: Record<BarGlyph, IconSvgElement> = {
  ring: SmartPhone01Icon,
  dnd: Moon02Icon,
  ringer: VibrateIcon,
  deep: Target02Icon,
  camera: Camera01Icon,
  scan: DocumentValidationIcon,
  volume: VolumeHighIcon,
  media: MusicNote01Icon,
  profile: UserCircleIcon,
  page: Home01Icon,
  phone: SmartPhone01Icon,
  screen: ComputerPhoneSyncIcon,
  clipboard: Clipboard,
  file: File01Icon,
  code: Key01Icon,
  photo: Image01Icon,
  link: Link01Icon,
  notification: Notification03Icon,
  note: Note01Icon,
  task: TaskDone01Icon,
  chat: BubbleChatIcon,
  spend: Money01Icon,
  habit: CheckmarkCircle02Icon,
  calc: Calculator01Icon,
  battery: BatteryFullIcon,
  time: Clock01Icon,
  call: Call02Icon,
  ponshi: AiBrain01Icon,
  pin: PinIcon,
  copy: Copy01Icon,
  hide: ViewOffIcon,
  torch: FlashlightIcon,
  lock: SquareLock01Icon,
  screenshot: CropIcon,
  panel: SlidersHorizontalIcon,
  recents: Layers01Icon,
  wifi: Wifi01Icon,
  bluetooth: BluetoothIcon,
  internet: GlobeIcon,
  alarm: AlarmClockIcon,
  timer: Timer02Icon,
  steps: FootprintsIcon,
  contact: Contact01Icon,
  folder: Folder01Icon,
  text: Message01Icon,
  reply: MailReply01Icon,
  missed: CallMissed01Icon,
  keyboard: KeyboardIcon,
}

// ---- app icons, from memory -------------------------------------------------------

/** Icons decoded ahead of time; a row draws one only once it is here, so typing never waits on an image. */
const iconsReady = new Set<string>()
const iconsWanted = new Set<string>()

/** Decodes the icons of [apps] while the bar is idle; [done] runs after each batch. */
function preloadIcons(phoneId: string, pkgs: string[], done: () => void) {
  const queue = pkgs.map((pkg) => imageUrl('icon', phoneId, pkg)).filter((url) => !iconsWanted.has(url))
  for (const url of queue) iconsWanted.add(url)
  const step = (deadline: IdleDeadline) => {
    const batch: Promise<void>[] = []
    while (queue.length && (deadline.timeRemaining() > 2 || batch.length < 4) && batch.length < 24) {
      const url = queue.shift()!
      const image = new Image()
      image.src = url
      batch.push(
        image.decode().then(
          () => void iconsReady.add(url),
          () => {},
        ),
      )
    }
    void Promise.all(batch).then(() => {
      if (batch.length) done()
      if (queue.length) requestIdleCallback(step, { timeout: 1000 })
    })
  }
  if (queue.length) requestIdleCallback(step, { timeout: 1000 })
}

// ---- timings ------------------------------------------------------------------------

/** Samples since the bar last hid; main keeps them for Copy stats (shared/bartiming.ts). */
const samples: BarTime[] = []
const time = (kind: BarTimeKind, ms: number, what?: string) => {
  if (samples.length < 500) samples.push({ kind, ms: Math.round(ms * 10) / 10, ...(what ? { what } : {}) })
}
/** After the next frame is painted. */
const afterPaint = (run: () => void) => requestAnimationFrame(() => setTimeout(run, 0))

// ---- rows the bar makes itself ---------------------------------------------------

function historyEntry(item: HistoryItem, search: string): BarEntry {
  const title = item.title || item.appName
  const line = (item.sender ? `${item.sender}: ${item.text}` : item.text).replace(/\s+/g, ' ').trim()
  return {
    id: `n:${item.id}`,
    kind: 'notification',
    title,
    detail: [item.appName, sinceLabel(item.time), line].filter(Boolean).join(', '),
    onPhone: false,
    data: {
      run: { label: 'Open', action: { do: 'notif', phoneId: item.phoneId, pkg: item.pkg, title: item.title, time: item.time, search } },
      icon: { app: item.pkg, label: item.appName },
      value: item.text,
      phoneId: item.phoneId,
    },
  }
}

const localRow = (id: string, title: string, glyph: BarGlyph, local: BarRow['local'], detail?: string): BarEntry => ({
  id,
  kind: 'command',
  title,
  detail,
  onPhone: false,
  data: { run: null, local, icon: { glyph } },
})

/** A key as the bar writes it: "⌥ ⌘ R", "Ctrl Alt R". */
const keysText = (accelerator: string) => shortcutKeys(accelerator).join(' ')

/** Whether a row can be given a global key: kept by id, and it runs something or types into the bar. */
const canHaveKey = (entry: BarEntry, indexed: boolean) => indexed && keyable(entry.id) && (!!entry.data.run || entry.data.local === 'fill')

/** Cmd+K on a row: Pin, Set shortcut, Copy, Hide from results. */
function rowActions(entry: BarEntry, data: BarData, indexed: boolean): BarEntry[] {
  const out: BarEntry[] = []
  const keep = indexed && remembered(entry.id)
  if (keep) {
    const pinned = data.memory.pins.includes(entry.id)
    out.push(localRow(pinned ? 'ra:unpin' : 'ra:pin', pinned ? 'Unpin' : 'Pin', 'pin', 'rowAction', pinned ? undefined : 'First when the bar opens'))
  }
  if (canHaveKey(entry, indexed)) {
    const key = data.keys[entry.id]
    out.push(
      key
        ? localRow('ra:key', 'Change shortcut', 'keyboard', 'rowAction', `${keysText(key)} runs it from anywhere`)
        : localRow('ra:key', 'Set shortcut', 'keyboard', 'rowAction', 'A key that runs it from anywhere, without the bar'),
    )
    if (key) out.push(localRow('ra:unkey', 'Remove shortcut', 'keyboard', 'rowAction', keysText(key)))
  }
  out.push(localRow('ra:copy', 'Copy', 'copy', 'rowAction', (entry.data.value ?? entry.title).split('\n')[0].slice(0, 80)))
  if (keep) out.push(localRow('ra:hide', 'Hide from results', 'hide', 'rowAction', 'Settings > Cache brings it back'))
  return out
}

type Level =
  | { kind: 'list' }
  /** An app's shortcuts or a contact's numbers; [back] is the text typed before. */
  | { kind: 'sub'; title: string; rows: BarEntry[]; back: string; placeholder?: string }
  | { kind: 'actions'; of: BarEntry; rows: BarEntry[]; back: string }
  /** Set shortcut: the next keys pressed become [of]'s global key. */
  | { kind: 'record'; of: BarEntry; back: string }

const TOP: Level = { kind: 'list' }

/** The phone bar's spark: a four-point star that turns a quarter every 700 ms while Ponshi thinks. */
function Spark({ thinking }: { thinking: boolean }) {
  return (
    <motion.svg
      viewBox="0 0 16 16"
      width={18}
      height={18}
      className="shrink-0 text-ink/85"
      animate={thinking ? { rotate: [0, 90] } : { rotate: 0 }}
      transition={thinking ? { duration: 0.7, ease: [0.4, 0, 0.2, 1], repeat: Infinity } : { duration: 0.3 }}
    >
      <path d="M8 0Q9.76 6.24 16 8Q9.76 9.76 8 16Q6.24 9.76 0 8Q6.24 6.24 8 0Z" fill="currentColor" />
    </motion.svg>
  )
}

/**
 * Search or ask: the global-shortcut bar. Typing ranks what the computer
 * already knows about the phone (shared/palette.ts, shared/bar.ts) with no
 * IPC; Enter runs a row through main (main/barrun.ts); Ponshi is asked only
 * when its row, always last, is picked.
 */
export function Bar() {
  const [data, setData] = useState<BarData>(() => emptyBarData(MAC ? 'darwin' : 'linux'))
  const dataRef = useRef(data)
  dataRef.current = data
  const [palette] = useState(
    () =>
      new Palette<BarRow>(
        barProviders(() => dataRef.current),
        barQueryProviders(() => dataRef.current, Date.now, { parseTask: (text) => parseTaskLine(text), today: () => taskDay.today() }),
      ),
  )
  const [built, setBuilt] = useState(0)
  const [, setIcons] = useState(0)
  const [text, setText] = useState('')
  const [selected, setSelected] = useState(0)
  const [offset, setOffset] = useState(0)
  const [level, setLevel] = useState<Level>(TOP)
  const [history, setHistory] = useState<{ text: string; rows: BarEntry[] }>({ text: '', rows: [] })
  // Phone file names stay in memory only until the bar hides.
  const [files, setFiles] = useState<{ text: string; rows: BarEntry[] }>({ text: '', rows: [] })
  const [opened, setOpened] = useState(0)
  const [fileSearch] = useState(
    () =>
      new LatestAsk<BarEntry[]>({
        minChars: FILES_MIN_CHARS,
        waitMs: FILES_WAIT_MS,
        ask: async (q) => (await request('files.search', { q, limit: FILES_ROWS })).entries.slice(0, FILES_ROWS).map((e) => phoneFileRow(e, dataRef.current.os)),
        land: (asked, rows) => setFiles({ text: asked, rows }),
      }),
  )
  const [note, setNote] = useState<string | null>(null)
  const [asked, setAsked] = useState<string | null>(null)
  const [answer, setAnswer] = useState<AssistantAnswer | null>(null)
  const [answerAt, setAnswerAt] = useState(0)
  /** The chat this talk is kept as on the phone, from the newest answer that named it. */
  const chatId = useRef<string | undefined>(undefined)
  const stream = useAssistantStream()
  const box = useRef<HTMLDivElement>(null)
  const input = useRef<HTMLInputElement>(null)
  const keyAt = useRef(0)
  const hiddenAt = useRef(0)
  const noteTimer = useRef<ReturnType<typeof setTimeout>>(undefined)

  const phone = data.phone
  const here = !!phone?.connected
  const assistant = here && phone.features.includes('assistant')

  // ---- data from main, and the index built from it, off the keystroke path ----
  useEffect(() => {
    void calm.invoke('barData').then(setData)
  }, [])
  usePush((event) => {
    if (event.type === 'barData') setData(event.data)
    if (event.type === 'barShown') shown(event.at)
    if (event.type === 'barFill') {
      // A row's key that needs the bar: its words typed, ready for the rest.
      stopRecording()
      setLevel(TOP)
      type(event.text)
      const field = input.current
      field?.focus()
      // After the open selects what was kept, the caret goes to the end so typing adds to the words.
      requestAnimationFrame(() => requestAnimationFrame(() => field?.setSelectionRange(field.value.length, field.value.length)))
    }
  })
  const firstBuild = useRef(true)
  useEffect(() => {
    if (firstBuild.current) {
      firstBuild.current = false
      palette.rebuild()
      setBuilt((n) => n + 1)
    } else {
      const id = requestIdleCallback(
        () => {
          palette.rebuild()
          setBuilt((n) => n + 1)
        },
        { timeout: 300 },
      )
      return () => cancelIdleCallback(id)
    }
  }, [data])
  useEffect(() => {
    if (!phone || !data.apps.length) return
    preloadIcons(
      phone.id,
      data.apps.map((a) => a.pkg),
      () => setIcons((n) => n + 1),
    )
  }, [phone?.id, data.apps])

  // ---- the rows ----
  const ranked = useMemo(() => {
    if (!text.trim()) return emptyRows(data, (id) => palette.find(id), Date.now())
    return palette.query(text, { memory: data.memory, now: Date.now(), phoneHere: here, limit: 30 }).map((r) => r.entry)
  }, [text, built])
  const rows = useMemo((): BarEntry[] => {
    if (level.kind === 'record') return []
    if (level.kind !== 'list') {
      const want = fold(text).trim()
      return want ? level.rows.filter((r) => fold(r.title).includes(want)) : level.rows
    }
    if (!text.trim()) {
      // After an answer, its choices are rows the arrows reach.
      const choices = !stream.busy && answer?.choices?.length ? answer.choices.map((c) => localRow(`choice:${c.id}`, c.label, 'ponshi', 'choice', c.detail)) : []
      return [...choices, ...ranked]
    }
    const extra = history.text === text ? history.rows.filter((h) => !ranked.some((r) => r.id === h.id)) : []
    const found = files.text === text ? files.rows : []
    const why = !phone ? 'No phone paired' : !here ? `${phone.name} is away` : !assistant ? ASSISTANT_OFF : null
    return [...mergeBelow(mergeBelow(ranked, extra), found), ponshiRow(text, assistant, why)]
  }, [ranked, history, files, level, text, answer, stream.busy, here, assistant])

  // -1: nothing chosen yet (Ponshi's choices wait for an arrow key).
  const pick = selected < 0 ? -1 : Math.min(selected, Math.max(0, rows.length - 1))
  // The window of SLOTS rows that holds the selection.
  let first = Math.min(offset, Math.max(0, rows.length - SLOTS))
  if (pick >= 0 && pick < first) first = pick
  if (pick >= first + SLOTS) first = pick - SLOTS + 1
  const current = pick >= 0 ? (rows[pick] as BarEntry | undefined) : undefined

  // ---- notification history, after the local rows are on screen ----
  useEffect(() => {
    const value = text.trim()
    if (level.kind !== 'list' || value.length < 2) return
    let gone = false
    const timer = setTimeout(() => {
      void calm.invoke('historySearch', { text: value, limit: HISTORY_ROWS }).then(
        (page) => {
          if (!gone) setHistory({ text, rows: page.items.map((item) => historyEntry(item, value)) })
        },
        () => {},
      )
    }, HISTORY_WAIT_MS)
    return () => {
      gone = true
      clearTimeout(timer)
    }
  }, [text, level.kind])

  // ---- phone files, asked of the phone after a short pause; only the answer for what is typed now lands ----
  const searchFiles = level.kind === 'list' && here && lists(data, 'filesSearch')
  useEffect(() => {
    if (searchFiles) fileSearch.type(text)
    else fileSearch.cancel()
  }, [text, searchFiles, opened])

  // ---- timing: keystroke to rows painted ----
  useLayoutEffect(() => {
    const at = keyAt.current
    if (!at) return
    keyAt.current = 0
    afterPaint(() => time('key', performance.now() - at))
  }, [text])

  // The window is the card plus its shadow room, which Liquid glass drops (main/windows.ts).
  useLayoutEffect(() => {
    const el = box.current
    if (!el) return
    const observer = new ResizeObserver(() => void calm.invoke('resizeBar', el.offsetHeight))
    observer.observe(el, { box: 'border-box' })
    return () => observer.disconnect()
  }, [])

  // ---- shown and hidden ----
  function reset() {
    stopRecording()
    setText('')
    setSelected(0)
    setOffset(0)
    setLevel(TOP)
    setAsked(null)
    setAnswer(null)
    chatId.current = undefined
    stream.reset()
  }
  function shown(at: number) {
    if (hiddenAt.current && Date.now() - hiddenAt.current > RESTORE_MS) reset()
    hiddenAt.current = 0
    // Text kept from before asks the phone for its files again.
    setOpened((n) => n + 1)
    const field = input.current
    field?.focus()
    requestAnimationFrame(() => field?.select())
    afterPaint(() => time('open', Math.max(0, Date.now() - at)))
  }
  useEffect(() => {
    const blur = () => {
      hiddenAt.current = Date.now()
      if (recording.current) cancelRecord()
      fileSearch.cancel()
      setFiles({ text: '', rows: [] })
      if (samples.length) void calm.invoke('barTimes', samples.splice(0))
    }
    const focus = () => input.current?.focus()
    // Esc from anywhere else in the bar (a source link, Copy) hides it too.
    const escape = (e: globalThis.KeyboardEvent) => {
      if (e.key === 'Escape' && e.target !== input.current && !recording.current) void calm.invoke('hideBar')
    }
    window.addEventListener('keydown', escape)
    window.addEventListener('blur', blur)
    window.addEventListener('focus', focus)
    input.current?.focus()
    return () => {
      window.removeEventListener('keydown', escape)
      window.removeEventListener('blur', blur)
      window.removeEventListener('focus', focus)
    }
  }, [])

  function say(message: string | null | undefined) {
    clearTimeout(noteTimer.current)
    setNote(message || null)
    if (message) noteTimer.current = setTimeout(() => setNote(null), 4000)
  }
  function hide() {
    void calm.invoke('hideBar')
  }
  function type(value: string) {
    keyAt.current = performance.now()
    setText(value)
    setSelected(0)
    setOffset(0)
  }
  function move(by: number) {
    if (!rows.length) return
    const next = pick < 0 ? (by > 0 ? 0 : rows.length - 1) : (pick + by + rows.length) % rows.length
    setSelected(next)
    if (next < first) setOffset(next)
    else if (next >= first + SLOTS) setOffset(next - SLOTS + 1)
    else setOffset(first)
  }
  function back() {
    if (level.kind === 'list') return false
    if (level.kind === 'record') stopRecording()
    setText(level.back)
    setLevel(TOP)
    setSelected(0)
    setOffset(0)
    return true
  }
  const remember = (change: MemoryChange) => void calm.invoke('barRemember', change)

  // ---- Ponshi ----
  async function ask(params: { text?: string; choice?: string }, label?: string) {
    if (!assistant) return say(!phone ? 'No phone paired' : !here ? `${phone.name} is away. Try again once it is back.` : ASSISTANT_OFF)
    if (stream.busy) return say('Ponshi is still answering')
    if (params.text || label) setAsked(params.text || label || '')
    setAnswer(null)
    setText('')
    setSelected(0)
    setOffset(0)
    // Enter to Ponshi's first words on screen (AnswerPanel): a cloud model's answer, timed apart from rows.
    setAnswerAt(performance.now())
    const result = await stream.run((tag) => request('assistant.ask', params, tag))
    if (!result) return
    if (result.chatId) chatId.current = result.chatId
    setAnswer(result)
    // Choices wait for an arrow key, so Enter alone never picks one.
    if (result.choices?.length) setSelected(-1)
  }

  // ---- running a row ----
  async function act(entry: BarEntry, action: RowAction | undefined) {
    if (!action) return
    const prefix = prefixKey(text)
    if (palette.find(entry.id) && remembered(entry.id)) remember({ t: 'pick', id: entry.id, prefix, at: Date.now() })
    const started = performance.now()
    let outcome
    try {
      outcome = await calm.invoke('barRun', action.action as BarAction)
    } catch {
      outcome = { ok: false, msg: 'That did not work' }
    }
    // A photo the person takes or a file fetched is not the bar's speed: only the rest count (shared/bartiming.ts).
    const what = (action.action as BarAction).do
    if (timedAction(what)) time('reply', performance.now() - started, what)
    if (!outcome.ok) return say(outcome.msg ?? 'That did not work')
    if (outcome.stay) {
      // Done, with a word to say (a screenshot on its way): one Esc then hides the bar.
      if (outcome.ok) type('')
      return say(outcome.msg)
    }
    reset()
    hide()
  }

  /** Opens Chats in the main window on this talk, as the phone keeps it; older phones don't say which chat, so a new one opens. */
  function continueChat() {
    const id = answer?.chatId ?? chatId.current
    void act(localRow('q:ponshi', '', 'ponshi', 'ponshi'), { label: 'Continue in Assistant', action: { do: 'chat', ...(id ? { chatId: id } : {}) } })
  }

  async function runRowAction(id: string, of: BarEntry) {
    back()
    if (id === 'ra:pin' || id === 'ra:unpin') {
      remember({ t: 'pin', id: of.id, on: id === 'ra:pin' })
      say(id === 'ra:pin' ? `${of.title} pinned` : `${of.title} unpinned`)
    } else if (id === 'ra:hide') {
      remember({ t: 'hide', id: of.id })
      say(`${of.title} hidden from results`)
    } else if (id === 'ra:copy') {
      await calm.invoke('barRun', { do: 'copy', text: of.data.value ?? of.title })
      say('Copied')
    } else if (id === 'ra:key') {
      startRecord(of)
    } else if (id === 'ra:unkey') {
      const outcome = await calm.invoke('setBarShortcut', of.id, '')
      say(outcome.ok ? `${of.title} has no shortcut now` : outcome.reason)
    }
  }

  // ---- Set shortcut: the next keys pressed, checked like Settings' shortcuts ----
  const recording = useRef(false)
  const recorder = useHotkeyRecorder({
    ignoreInputs: false,
    validate: (hotkey) => acceleratorFromHotkey(hotkey) !== null,
    onRecord: (hotkey) => {
      const accelerator = acceleratorFromHotkey(hotkey)
      if (accelerator) void saveKey(accelerator)
    },
    onCancel: () => cancelRecord(),
  })
  // Handlers set up once (blur, pushes) reach the recorder and the level as they are now.
  const recorderRef = useRef(recorder)
  recorderRef.current = recorder
  const levelRef = useRef(level)
  levelRef.current = level
  function startRecord(of: BarEntry) {
    setLevel({ kind: 'record', of, back: text })
    setText('')
    say(null)
    recording.current = true
    // CalmOS's own shortcuts step aside so their keys reach the recorder.
    void calm.invoke('shortcutRecording', true)
    recorder.startRecording()
  }
  function stopRecording() {
    if (!recording.current) return
    recording.current = false
    if (recorderRef.current.isRecording) recorderRef.current.cancelRecording()
    void calm.invoke('shortcutRecording', false)
  }
  function cancelRecord() {
    const was = levelRef.current
    stopRecording()
    if (was.kind === 'record') {
      setLevel(TOP)
      setText(was.back)
    }
  }
  async function saveKey(accelerator: string) {
    const was = levelRef.current
    if (was.kind !== 'record') return
    const of = was.of
    const run = of.data.run?.action
    const outcome = await calm
      .invoke('setBarShortcut', of.id, accelerator, { title: of.title, ...(run ? { action: run } : {}), ...(of.data.local === 'fill' ? { fill: of.fill ?? of.title } : {}) })
      .catch(() => ({ ok: false as const, reason: 'This shortcut was not saved' }))
    if (levelRef.current !== was) return
    if (!outcome.ok) {
      // Another key may work: still listening.
      say(outcome.reason)
      recorder.startRecording()
      return
    }
    stopRecording()
    setLevel(TOP)
    setText(was.back)
    say(`${keysText(accelerator)} runs ${of.title} now`)
  }

  /** Tab on a row: a contact's numbers, or an app's shortcuts; false for rows with neither. */
  async function openSub(entry: BarEntry) {
    const contact = entry.data.contact
    if (contact) {
      setLevel({ kind: 'sub', title: contact.name, rows: contactSubRows(contact, data), back: text, placeholder: `Numbers of ${contact.name}` })
      setText('')
      setSelected(0)
      setOffset(0)
      return true
    }
    const app = entry.data.shortcuts
    if (!app) return false
    if (!here) {
      say(phone ? `${phone.name} is away` : 'No phone paired')
      return true
    }
    const run = entry.data.run?.action
    const mirror = run?.do === 'app' ? run.mirror : false
    try {
      const { shortcuts } = await request('app.shortcuts', { pkg: app.pkg })
      if (!shortcuts.length) {
        say(`${app.label} has no shortcuts`)
        return true
      }
      const list: BarEntry[] = shortcuts.slice(0, 30).map((s) => ({
        id: `sc:${app.pkg}:${s.id}`,
        kind: 'app',
        title: s.label,
        detail: app.label,
        onPhone: true,
        data: {
          run: { label: 'Open', action: { do: 'app', pkg: app.pkg, shortcutId: s.id, mirror } },
          alt: mirror ? { label: 'Open on phone only', action: { do: 'app', pkg: app.pkg, shortcutId: s.id, mirror: false } } : undefined,
          icon: { app: app.pkg, label: app.label },
        },
      }))
      setLevel({ kind: 'sub', title: app.label, rows: list, back: text })
      setText('')
      setSelected(0)
      setOffset(0)
    } catch (e) {
      say(e instanceof RequestError ? e.message : 'The phone did not answer')
    }
    return true
  }

  function run(entry: BarEntry | undefined, which: 'run' | 'alt' | 'third') {
    if (!entry) return
    const row = entry.data
    if (row.local === 'ponshi') {
      if (which === 'third') return continueChat()
      return void ask({ text: text.trim() })
    }
    if (row.local === 'choice') {
      if (which === 'third') return continueChat()
      return void ask({ choice: entry.id.slice('choice:'.length) }, entry.title)
    }
    if (row.local === 'rowAction' && level.kind === 'actions') return void runRowAction(entry.id, level.of)
    if (row.local === 'quiet') return say(entry.detail)
    if (row.local === 'fill') {
      // From a contact's Text, the words go into the bar's own field.
      if (level.kind !== 'list') setLevel(TOP)
      return type(entry.fill ?? entry.title)
    }
    void act(entry, which === 'run' ? (row.run ?? undefined) : which === 'alt' ? row.alt : row.third)
  }

  function onKey(e: KeyboardEvent<HTMLInputElement>) {
    if (e.nativeEvent.isComposing) return
    const mod = MAC ? e.metaKey : e.ctrlKey
    const key = e.key
    if (key === 'ArrowDown' || (e.ctrlKey && !e.metaKey && key.toLowerCase() === 'n')) {
      e.preventDefault()
      return move(1)
    }
    if (key === 'ArrowUp' || (e.ctrlKey && !e.metaKey && key.toLowerCase() === 'p')) {
      e.preventDefault()
      return move(-1)
    }
    if (key === 'Enter') {
      e.preventDefault()
      // With an answer showing and nothing typed, Cmd+Enter goes on in the Assistant too.
      if (mod && !text.trim() && asked && level.kind === 'list') return continueChat()
      return run(current, e.altKey ? 'alt' : mod ? 'third' : 'run')
    }
    if (key === 'Tab') {
      e.preventDefault()
      if (e.shiftKey) return void back()
      if (!current || (current.data.local && current.data.local !== 'fill')) return
      void openSub(current).then((opened) => {
        if (!opened) type(current.fill ?? current.title)
      })
      return
    }
    if (key === 'Backspace' && !text && level.kind !== 'list') {
      e.preventDefault()
      return void back()
    }
    if (mod && /^[1-9]$/.test(key)) {
      e.preventDefault()
      return run(rows[first + Number(key) - 1], 'run')
    }
    if (mod && key.toLowerCase() === 'k') {
      e.preventDefault()
      if (!current || (current.data.local && current.data.local !== 'fill')) return
      setLevel({ kind: 'actions', of: current, rows: rowActions(current, data, !!palette.find(current.id)), back: text })
      setText('')
      setSelected(0)
      setOffset(0)
      return
    }
    if (key === 'Escape') {
      e.preventDefault()
      if (back()) return
      if (text) return type('')
      if (asked) {
        setAsked(null)
        setAnswer(null)
        stream.reset()
        return
      }
      return hide()
    }
  }

  // ---- what shows ----
  const shownAnswer = answer?.text || stream.text || (stream.busy ? '' : null)
  const placeholder =
    level.kind === 'sub'
      ? (level.placeholder ?? `Shortcuts of ${level.title}`)
      : level.kind === 'actions'
        ? `Actions for ${level.of.title}`
        : level.kind === 'record'
          ? `Press the keys for ${level.of.title}, or Esc`
          : asked
            ? 'Ask a follow-up'
            : 'Search or ask'
  const ponshiPicked = current?.data.local === 'ponshi'
  const status = note ? (
    <span className="truncate">{note}</span>
  ) : level.kind === 'record' ? (
    <span className="truncate">A key that works everywhere, so it takes over the same keys inside other apps.</span>
  ) : ponshiPicked && !assistant ? (
    <span className="truncate">{!phone ? 'No phone paired' : !here ? `${phone.name} is away.` : ASSISTANT_OFF}</span>
  ) : !phone ? (
    <span className="truncate">No phone paired. Pair one in CalmOS to reach it from here.</span>
  ) : here ? (
    <span className="truncate">{[phone.name, data.device ? `${data.device.battery}%${data.device.charging ? ' charging' : ''}` : null, pathLabel(phone.path)].filter(Boolean).join(' · ')}</span>
  ) : (
    <>
      <span className="truncate">{phone.name} is away.</span>
      <button onClick={() => void calm.invoke('tryNow')} className="shrink-0 text-ink/70 underline-offset-2 hover:text-ink hover:underline">
        Try now
      </button>
    </>
  )

  return (
    <div ref={box} className="p-3 liquid:p-0">
      <div className="overflow-hidden rounded-[26px] bg-bg shadow-[0_12px_40px_rgba(0,0,0,0.35),0_0_0_1px_var(--surface-strong)] liquid:bg-[var(--page)] liquid:glass-rim">
        <div className="flex h-14 items-center gap-3 pl-5 pr-4">
          <Spark thinking={stream.busy && !stream.text} />
          <input
            ref={input}
            className="selectable min-w-0 flex-1 bg-transparent text-[16px] outline-none placeholder:text-ink/40"
            value={text}
            placeholder={placeholder}
            spellCheck={false}
            autoComplete="off"
            onChange={(e) => type(e.target.value)}
            onKeyDown={onKey}
          />
        </div>
        <div className="flex h-6 items-center gap-2 px-5 pb-1.5 text-[12.5px] text-ink/45">{status}</div>
        {rows.length ? (
          <div className="border-t border-ink/[0.08] px-2 py-1.5" role="listbox">
            {Array.from({ length: SLOTS }, (_, slot) => {
              const entry = rows[first + slot] as BarEntry | undefined
              return (
                <Slot
                  key={slot}
                  entry={entry}
                  slot={slot}
                  selected={first + slot === pick}
                  away={!here}
                  phoneId={phone?.id ?? ''}
                  shortcut={entry ? data.keys[entry.id] : undefined}
                  onPick={() => {
                    setSelected(first + slot)
                    run(entry, 'run')
                  }}
                />
              )
            })}
            {rows.length > SLOTS ? (
              <div className="px-3 pb-0.5 pt-1 text-[11.5px] text-ink/35">
                {first + 1} to {Math.min(rows.length, first + SLOTS)} of {rows.length}
              </div>
            ) : null}
          </div>
        ) : null}
        {asked && (shownAnswer !== null || stream.error) ? (
          <AnswerPanel
            asked={asked}
            text={shownAnswer}
            error={stream.error}
            answer={answer}
            onFirstText={() => time('ponshi', performance.now() - answerAt)}
            onContinue={continueChat}
          />
        ) : null}
      </div>
    </div>
  )
}

/** One row of the fixed pool; an empty slot draws nothing and keeps its element. */
const Slot = memo(function Slot({
  entry,
  slot,
  selected,
  away,
  phoneId,
  shortcut,
  onPick,
}: {
  entry: BarEntry | undefined
  slot: number
  selected: boolean
  away: boolean
  phoneId: string
  /** The row's global key, when it has one. */
  shortcut?: string
  onPick: () => void
}) {
  if (!entry) return <div hidden />
  const row = entry.data
  const hint =
    row.local === 'quiet'
      ? ''
      : selected
        ? `↵ ${row.local === 'ponshi' ? 'Ask' : row.local === 'choice' ? 'Choose' : row.local === 'fill' ? 'Type' : (row.run?.label ?? 'Run')}`
        : shortcut
          ? keysText(shortcut)
          : `${MOD}${slot + 1}`
  return (
    <div
      role="option"
      aria-selected={selected}
      onMouseDown={(e) => e.preventDefault()}
      onClick={onPick}
      className={`flex h-11 cursor-default items-center gap-3 rounded-[14px] px-3 ${selected ? 'bg-surface-strong liquid:glass-rim' : ''}`}
    >
      <RowIconView entry={entry} phoneId={row.phoneId ?? phoneId} />
      <div className="min-w-0 flex-1">
        <div className="truncate text-[14.5px] leading-tight">{entry.title}</div>
        {entry.detail ? <div className="truncate text-[12px] leading-tight text-ink/45">{entry.detail}</div> : null}
      </div>
      {entry.onPhone && row.local !== 'ponshi' ? (
        <span className={`shrink-0 rounded-full px-2 py-0.5 text-[11px] ${away ? 'bg-ink/[0.06] text-ink/40' : 'bg-ink/[0.06] text-ink/50'}`}>{away ? 'phone away' : 'on phone'}</span>
      ) : null}
      <span className={`shrink-0 text-[12px] ${selected ? 'text-ink/60' : 'text-ink/30'}`}>{hint}</span>
    </div>
  )
})

function RowIconView({ entry, phoneId }: { entry: BarEntry; phoneId: string }) {
  const icon = entry.data.icon
  if ('glyph' in icon) {
    return (
      <span className="grid size-7 shrink-0 place-items-center rounded-[9px] bg-ink/[0.06] text-ink/70">
        <Icon icon={GLYPHS[icon.glyph]} size={17} />
      </span>
    )
  }
  const url = phoneId ? imageUrl('icon', phoneId, icon.app) : ''
  if (url && iconsReady.has(url)) return <img src={url} alt="" draggable={false} className="size-7 shrink-0 rounded-[9px]" />
  return <span className="grid size-7 shrink-0 place-items-center rounded-[9px] bg-ink/[0.08] text-[13px] text-ink/60">{letterOf(icon.label)}</span>
}

/** Ponshi's answer, streamed under the list, with its sources and a way on to the full chat. */
function AnswerPanel({
  asked,
  text,
  error,
  answer,
  onFirstText,
  onContinue,
}: {
  asked: string
  text: string | null
  error: string | null
  answer: AssistantAnswer | null
  onFirstText: () => void
  onContinue: () => void
}) {
  const [copied, setCopied] = useState(false)
  const timed = useRef(false)
  useEffect(() => {
    timed.current = false
  }, [asked])
  useEffect(() => {
    if (text && !timed.current) {
      timed.current = true
      onFirstText()
    }
  }, [text])
  return (
    <div className="border-t border-ink/[0.08]">
      <div className="scroll max-h-[360px] px-5 pb-4 pt-3">
        <div className="selectable pb-1.5 text-[13px] text-ink/45">{asked}</div>
        {error ? (
          <div className="text-[15px] text-ink/70">{error}</div>
        ) : text ? (
          <Markdown text={text} className={`text-[15px] leading-[1.55] ${answer?.failed ? 'text-ink/60' : ''}`} />
        ) : (
          <div className="text-[15px] text-ink/45">Thinking…</div>
        )}
        {answer?.sources?.length ? (
          <div className="flex flex-wrap gap-x-3 gap-y-1 pt-3 text-[12.5px]">
            {answer.sources.map((url) => (
              <button key={url} onClick={() => void calm.invoke('openExternal', url)} className="max-w-[260px] truncate text-ink/50 underline-offset-2 hover:text-ink hover:underline">
                {url.replace(/^https?:\/\/(www\.)?/, '').split('/')[0]}
              </button>
            ))}
          </div>
        ) : null}
        <div className="flex justify-end gap-4 pt-2">
          {text ? (
            <button
              onClick={() => {
                void navigator.clipboard.writeText(text).then(() => {
                  setCopied(true)
                  setTimeout(() => setCopied(false), 1500)
                })
              }}
              className="text-[12.5px] text-ink/45 hover:text-ink"
            >
              {copied ? 'Copied' : 'Copy'}
            </button>
          ) : null}
          <button onClick={onContinue} className="text-[12.5px] text-ink/45 hover:text-ink">
            Continue in Assistant <span className="text-ink/30">{MOD}↵</span>
          </button>
        </div>
      </div>
    </div>
  )
}
