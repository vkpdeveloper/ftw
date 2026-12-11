import { expect, test } from 'bun:test'
import type { Peer } from '../src/core/peer'
import { available, firstMprisPlayer, handleRemote, MAX_REMOTE_IN_FLIGHT, missingWords, parseMacVolume, parsePactl, parseWpctl, plan, powershellArgs, type RemoteContext, type Tools } from '../src/main/remote'
import { REMOTE_ACTIONS } from '../src/shared/protocol'

const tools = (names: string[], wayland = false): Tools => ({ has: (name) => names.includes(name), wayland })
const argv = (steps: ReturnType<typeof plan>) => steps.map((s) => (s.kind === 'exec' ? s.argv : s))

test('every action is a fixed command on each system', () => {
  const linux = tools(['playerctl', 'dbus-send', 'wpctl', 'pactl', 'loginctl', 'xdg-screensaver', 'xdotool'])
  for (const action of REMOTE_ACTIONS) {
    for (const step of [...plan('darwin', action, linux, 40), ...plan('win32', action, linux, 40), ...plan('linux', action, linux, 40)]) {
      if (step.kind === 'exec') expect(step.argv.every((a) => typeof a === 'string' && a.length > 0)).toBe(true)
      if (step.kind === 'keys') expect(step.vk.every((v) => v > 0 && v < 256)).toBe(true)
    }
  }
})

test('Windows presses the media and volume keys and locks with LockWorkStation', () => {
  const none = tools([])
  expect(plan('win32', 'play_pause', none)).toEqual([{ kind: 'keys', vk: [0xb3] }])
  expect(plan('win32', 'next', none)).toEqual([{ kind: 'keys', vk: [0xb0] }])
  expect(plan('win32', 'prev', none)).toEqual([{ kind: 'keys', vk: [0xb1] }])
  expect(plan('win32', 'volume_up', none)).toEqual([{ kind: 'keys', vk: [0xaf] }])
  expect(plan('win32', 'volume_down', none)).toEqual([{ kind: 'keys', vk: [0xae] }])
  expect(plan('win32', 'mute', none)).toEqual([{ kind: 'keys', vk: [0xad] }])
  expect(plan('win32', 'slide_next', none)).toEqual([{ kind: 'keys', vk: [0x22] }])
  expect(plan('win32', 'slides_start', none)).toEqual([{ kind: 'keys', vk: [0x74] }])
  expect(argv(plan('win32', 'lock', none))).toEqual([['rundll32.exe', 'user32.dll,LockWorkStation']])
  expect(plan('win32', 'volume_set', none, 50)).toEqual([])
})

test('Linux prefers playerctl and wpctl, then falls back', () => {
  const all = tools(['playerctl', 'dbus-send', 'wpctl', 'pactl', 'loginctl', 'xdotool'])
  expect(argv(plan('linux', 'play_pause', all))).toEqual([['playerctl', 'play-pause'], { kind: 'mpris', method: 'PlayPause' }])
  expect(argv(plan('linux', 'volume_up', all))).toEqual([
    ['wpctl', 'set-volume', '-l', '1.0', '@DEFAULT_AUDIO_SINK@', '6%+'],
    ['pactl', 'set-sink-volume', '@DEFAULT_SINK@', '+6%'],
  ])
  expect(argv(plan('linux', 'lock', all))).toEqual([['loginctl', 'lock-session']])
  expect(argv(plan('linux', 'slide_prev', all))).toEqual([['xdotool', 'key', 'Prior']])
  expect(argv(plan('linux', 'slide_next', tools(['wtype'], true)))).toEqual([['wtype', '-k', 'Next']])
  expect(plan('linux', 'slide_next', tools([], true))).toEqual([])
  expect(missingWords('linux', 'slide_next', tools([], true))).toContain('wtype')
})

test('a volume level from the phone is clamped to a whole number before it reaches a command', () => {
  const pw = tools(['wpctl'])
  expect(argv(plan('linux', 'volume_set', pw, 42.6))).toEqual([['wpctl', 'set-volume', '@DEFAULT_AUDIO_SINK@', '0.43']])
  expect(argv(plan('linux', 'volume_set', pw, 900))).toEqual([['wpctl', 'set-volume', '@DEFAULT_AUDIO_SINK@', '1.00']])
  expect(argv(plan('darwin', 'volume_set', pw, '-5'))).toEqual([['osascript', '-e', 'set volume output volume 0']])
  expect(plan('darwin', 'volume_set', pw, '1; do shell script "x"')).toEqual([])
  expect(plan('linux', 'volume_set', pw, undefined)).toEqual([])
})

test('macOS needs Accessibility only for pressed keys', () => {
  const none = tools([])
  const media = plan('darwin', 'play_pause', none)
  expect(media).toHaveLength(1)
  expect(media[0]).toMatchObject({ kind: 'exec', access: true })
  expect(plan('darwin', 'volume_up', none)[0]).not.toHaveProperty('access')
  expect(plan('darwin', 'lock', none)[0]).not.toHaveProperty('access')
  expect(plan('darwin', 'slides_start', none)).toEqual([])
  expect(available('darwin', none)).not.toContain('slides_start')
  expect(available('win32', none)).not.toContain('volume_set')
})

test('volumes read from each tool', () => {
  expect(parseMacVolume('output volume:50, input volume:75, alert volume:100, output muted:false')).toEqual({ volume: 50, muted: false })
  expect(parseMacVolume('output volume:missing value, input volume:75, alert volume:100, output muted:missing value')).toEqual({})
  expect(parseWpctl('Volume: 0.40 [MUTED]\n')).toEqual({ volume: 40, muted: true })
  expect(parseWpctl('Volume: 1.20')).toEqual({ volume: 100, muted: false })
  expect(parsePactl('Volume: front-left: 26214 /  40% / -23.88 dB,   front-right: 26214 /  40% / -23.88 dB', 'Mute: no')).toEqual({ volume: 40, muted: false })
})

test('the MPRIS player comes from the bus list', () => {
  expect(firstMprisPlayer('array [\n string "org.freedesktop.DBus"\n string "org.mpris.MediaPlayer2.spotify"\n]')).toBe('org.mpris.MediaPlayer2.spotify')
  expect(firstMprisPlayer('array [ string "org.freedesktop.DBus" ]')).toBeNull()
})

test('PowerShell scripts go encoded, never on a command line as text', () => {
  const args = powershellArgs("Write-Output 'hi'")
  expect(args.slice(0, 5)).toEqual(['-NoProfile', '-NonInteractive', '-ExecutionPolicy', 'Bypass', '-EncodedCommand'])
  expect(Buffer.from(args[5], 'base64').toString('utf16le')).toBe("Write-Output 'hi'")
})

function fakePeer() {
  const replies: { id: number; error?: string }[] = []
  const peer = {
    reply: (id: number) => replies.push({ id }),
    replyError: (id: number, code: string) => replies.push({ id, error: code }),
  } as unknown as Peer
  return { peer, replies }
}

test('the switch off denies every request', async () => {
  const { peer, replies } = fakePeer()
  const context: RemoteContext = { os: 'linux', enabled: false, trusted: () => true, tools: tools(['loginctl']) }
  await handleRemote(peer, { t: 'remote.control', id: 1, action: 'lock' }, context)
  await handleRemote(peer, { t: 'remote.state', id: 2 }, context)
  expect(replies).toEqual([
    { id: 1, error: 'denied' },
    { id: 2, error: 'denied' },
  ])
})

test('a flood of requests is turned away instead of starting a process each', async () => {
  const { peer, replies } = fakePeer()
  // Reading the volume runs wpctl, so each request waits on a process (or its failure to start).
  const context: RemoteContext = { os: 'linux', enabled: true, trusted: () => true, tools: tools(['wpctl']) }
  const running = Array.from({ length: MAX_REMOTE_IN_FLIGHT + 2 }, (_, i) => handleRemote(peer, { t: 'remote.state', id: i + 1 }, context))
  await Promise.all(running)
  const busy = replies.filter((r) => r.error === 'failed')
  expect(busy.map((r) => r.id).sort()).toEqual([MAX_REMOTE_IN_FLIGHT + 1, MAX_REMOTE_IN_FLIGHT + 2])
  // Once they finish, the next one is answered.
  await handleRemote(peer, { t: 'remote.state', id: 99 }, context)
  expect(replies.at(-1)).toEqual({ id: 99 })
})
