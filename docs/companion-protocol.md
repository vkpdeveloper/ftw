# CalmOS companion protocol, v1

How the phone (FTW/CalmOS, Kotlin) and the desktop app (`apps/desktop`, Electron + TypeScript) talk. Both sides implement this file. If something here turns out wrong, change it in a separate `docs(protocol): ...` commit and say so in the PR.

## Paths

- Same network: the phone advertises `_calmos._tcp` with Android NSD. TXT records: `id` (phone key fingerprint), `name`. The desktop browses it with Bonjour/mDNS.
- Tailscale: the desktop reads `tailscale status --json` (macOS CLI lives at `/Applications/Tailscale.app/Contents/MacOS/Tailscale`) and treats online peers with `OS == "android"` as candidates on their first `TailscaleIPs` entry.
- Relay: not in v1.

The phone listens on TCP port **47811** on all interfaces. The desktop dials. After pairing, the desktop remembers every address that worked plus the Tailscale name, tries them all, and keeps the first that completes a handshake. Retry backoff: 2 s, doubling, max 60 s. Retry immediately when the desktop's network changes or it wakes from sleep.

Settings on both sides show which path is in use: `Same Wi-Fi` (private LAN address) or `Tailscale` (100.64.0.0/10 or `fd7a:115c:a1e0::/48`).

## Encryption

Every connection runs **`Noise_XX_25519_AESGCM_SHA256`** exactly as in the Noise spec (revision 34), prologue = ASCII `calmos-companion-v1`. Both implementations must pass the official cacophony test vectors for that protocol name before talking to each other.

- Each device has one static X25519 key pair made on first use.
  - Phone: the private key is stored encrypted by a non-exportable AES-GCM key in the Android Keystore (`calmos_companion_wrap`). The public key and ciphertext live in app files.
  - Desktop: the private key is encrypted with Electron `safeStorage` (macOS Keychain, Windows DPAPI, Linux Secret Service via libsecret or KWallet). If `safeStorage.isEncryptionAvailable()` is false on Linux, refuse to pair and say why; never store the key in plain text.
- Fingerprint of a device = lowercase hex of the first 8 bytes of SHA-256(static public key).
- Framing on TCP: every Noise message (handshake or transport) is sent as a 2-byte big-endian length followed by the message. Max message 65535 bytes.
- Handshake payloads (JSON, UTF-8, inside the Noise messages):
  - msg 1 (desktop -> phone): empty.
  - msg 2 (phone -> desktop): `{"name":"Pixel 9","platform":"android","pairing":true|false}`. `pairing` is true while the phone's pairing screen is open.
  - msg 3 (desktop -> phone): `{"name":"Vaibhav's MacBook","platform":"macos|linux|windows","mode":"pair"|"connect"}`.
- After the handshake:
  - `mode:"connect"`: the phone closes the socket unless the desktop's static key is paired. The desktop closes unless the phone's static key matches the one it paired with.
  - `mode:"pair"`: allowed only while the phone's pairing screen is open. Both sides compute the **pairing code**: `SHA-256(ASCII "calmos-pair" || h)` where `h` is the final handshake hash; take the first 4 bytes as a big-endian unsigned int, mod 1 000 000, zero padded to 6 digits. Both screens show the code and the other device's name. The person taps **Pair** on the phone. The phone then sends `{"t":"pair.ok","phoneName":"..."}` and both store the peer's static public key, name and platform. The same connection then carries on as a connected session: both sides send `hello`. If either side closes it instead, the desktop reconnects with `mode:"connect"`. Cancel on either side sends `{"t":"pair.no"}` and closes. The pairing window closes after 2 minutes.
- Transport messages: Noise's own nonce counter, AES-GCM nonce = 4 zero bytes + 8-byte big-endian counter (as the spec says). No rekey in v1. Close and reconnect if the counter would pass 2^63.

### Plaintext inside a transport message

First byte is the kind:

- `0x01` JSON message: the rest is one UTF-8 JSON object (see below).
- `0x02` stream chunk: 4-byte big-endian stream id, then raw bytes (at most 60 000 bytes per chunk).
- `0x03` JSON part: a JSON message too long for one transport message (65 519 bytes of plaintext). Its UTF-8 bytes are split across `0x03` messages and the last piece is sent as a normal `0x01`. The receiver joins the pieces in order. Max 16 MB per message. Lists such as `notif.list` or `sms.messages` can need this.

Stream ids: the desktop uses odd numbers, the phone even, so they never collide. A stream is always announced first by a JSON message carrying `"stream": <id>`, and ends with `{"t":"stream.end","stream":id,"sha256":"<hex>"}` or `{"t":"stream.cancel","stream":id}`. Back-pressure: the receiver sends `{"t":"stream.ack","stream":id,"bytes":N}` every 1 MB, where N is the total stream bytes received so far (headers not counted); the sender keeps at most 4 MB unacknowledged.

## Messages

Envelope: `{"t":"<type>", ...fields}`. Requests carry an `"id"` (integer, unique per sender per connection). The envelope owns `t` and `id`, so request fields never use those names: ids of things are named for what they point at (`chatId`, `photoId`, `profileId`, `itemId`). Replies are `{"t":"ok","re":<id>, ...data}` or `{"t":"err","re":<id>,"code":"<code>","msg":"<plain words>"}`. Messages without `id` are events and get no reply. Unknown `t` values are ignored (log once), so either side can ship new messages first.

Error codes: `denied` (Android permission off), `unsupported` (feature not on this device or not built), `not_found`, `busy`, `failed`.

Times are Unix milliseconds. Images are PNG or JPEG, base64 in a `data` field only when under 64 KB, otherwise sent as a stream.

### Session

| t | From | Fields | Notes |
|---|---|---|---|
| `hello` | both | `v:1`, `app` (version string), `features: string[]` | First message after the handshake. `features` lists what this side can do right now, using the group names below (e.g. `"sms"` only if the CalmOS Link app is installed and allowed). |
| `ping` / `pong` | both | | Ping every 20 s. Drop the connection after 60 s with nothing received. |
| `unpair` | both | | The other side forgets this device and closes. |
| `appearance` | phone | `theme: "dark"\|"light"`, `ink: "#RRGGBB"`, `font: string` | Sent after hello and on change. The desktop matches the phone's look. |

### Feature group `notifications`

| t | From | Fields |
|---|---|---|
| `notif.posted` | phone | `key`, `pkg`, `appName`, `title`, `text`, `time`, `canReply`, `actions: [{id, title}]`, `messages?: [{sender, text, time}]` (MessagingStyle history), `silent: bool` |
| `notif.removed` | phone | `key` |
| `notif.list` | desktop, request | reply `items: notif.posted[]` |
| `notif.dismiss` | desktop | `key` |
| `notif.reply` | desktop, request | `key`, `text` |
| `notif.action` | desktop, request | `key`, `actionId` |
| `app.icon` | desktop, request | `pkg` -> reply `data` (PNG base64, 96 px) |

The phone only forwards what it would show itself: the Offers filter, DND hiding and deep mode rules apply first. Ongoing and media notifications are not forwarded (media goes through `media.*`).

### `otp`

| t | From | Fields |
|---|---|---|
| `otp` | phone | `code`, `appName`, `time` |

The desktop copies it to the clipboard and shows it. It clears the clipboard after 60 s if the clipboard still holds the code.

### `sms` (needs the CalmOS Link app on the phone)

| t | From | Fields |
|---|---|---|
| `sms.threads` | desktop, request | `limit?` -> `threads: [{threadId, address, name?, snippet, time, unread}]` |
| `sms.messages` | desktop, request | `threadId`, `before?`, `limit?` -> `messages: [{id, threadId, address, body, time, out: bool}]` |
| `sms.send` | desktop, request | `address`, `body` |
| `sms.new` | phone | `message` (same shape as above) |

### `calls`

| t | From | Fields |
|---|---|---|
| `call.state` | phone | `state: "ringing"\|"active"\|"idle"`, `number?`, `name?` |
| `call.answer` / `call.decline` | desktop, request | |
| `call.dial` | desktop, request | `number` |
| `contacts.search` | desktop, request | `q` -> `contacts: [{name, numbers: string[]}]` |

### `clipboard`, `files`, `links`, `photos`

| t | From | Fields |
|---|---|---|
| `clip.set` | both | `text` |
| `file.offer` | both | `stream`, `name`, `size`, `mime` | Receiver saves to Downloads (phone: MediaStore Downloads/CalmOS; desktop: ~/Downloads). Sender starts streaming right away. |
| `link.open` | both | `url` |
| `photos.recent` | desktop, request | `limit?`, `before?` (a time; photos added before it) -> `photos: [{id, name, added, width, height, size}]` |
| `photos.thumb` | desktop, request | `photoId` -> `data` (JPEG base64, 256 px long side) |
| `photos.get` | desktop, request | `photoId` -> `stream`, `name`, `size`, `mime`, then the stream |

### `device`, `media`, `apps`

| t | From | Fields |
|---|---|---|
| `device.status` | phone (event and request reply) | `battery`, `charging`, `ringer: "normal"\|"vibrate"\|"silent"`, `dnd: bool` |
| `ringer.set` | desktop, request | `mode` |
| `dnd.set` | desktop, request | `on` |
| `find.ring` | desktop, request | `on` | Loud on the alarm stream even on silent, until `on:false` or touched on the phone. |
| `media.state` | phone | `playing`, `title?`, `artist?`, `appName?`, `pkg?`, `position?`, `duration?`, `art?` (JPEG base64, 256 px) or `null` when nothing plays |
| `media.control` | desktop, request | `action: "play"\|"pause"\|"next"\|"prev"\|"volume_up"\|"volume_down"` |
| `apps.list` | desktop, request | -> `apps: [{pkg, label}]` |
| `app.open` | desktop, request | `pkg`, `shortcutId?` |
| `app.shortcuts` | desktop, request | `pkg` -> `shortcuts: [{id, label}]` |

### `calm`: deep mode, profiles, sync, screen time

| t | From | Fields |
|---|---|---|
| `deep.state` | phone (event and request reply) | `active`, `goal?`, `endsAt?` |
| `deep.start` | desktop, request | `goal?`, `minutes` (25, 50 or 90) |
| `deep.end` | desktop, request | |
| `profile.state` | phone | `id`, `name`, `profiles: [{id, name}]` |
| `profile.set` | desktop, request | `profileId` |
| `sync.list` | desktop, request | `kind: "tasks"\|"spends"\|"habits"\|"notes"` -> `items: object[]` |
| `sync.upsert` | desktop, request | `kind`, `item` -> `item` |
| `sync.delete` | desktop, request | `kind`, `itemId`, `date?` (tasks: the task's day) |
| `sync.changed` | phone | `kind` | The desktop calls `sync.list` again. |
| `screentime.days` | desktop, request | `days` (1 to 7) -> `days: [{date: "YYYY-MM-DD", apps: [{pkg, label, minutes}]}]` |

The phone is the only source of truth for tasks, spends, habits and notes; the desktop keeps a read cache for when the phone is away and does not edit offline. Item shapes are whatever the phone's own models serialize to (documented in the phone PR). A kind the phone does not have replies `unsupported`. `sync.upsert` with an item that has no `id` creates it; otherwise the desktop sends back the whole item it got, with its edits. Fields the desktop reads (everything else is shown as-is or ignored):

- tasks: `id`, `text`, `done`, `createdAt`, `completedAt?`, `order`, `time?` ("HH:mm"), `date` ("YYYY-MM-DD")
- spends: `id`, `amount`, `currency`, `category?`, `merchant?`, `remark?`, `day` ("YYYY-MM-DD"), `time` (ms). Upsert only creates, from `amount`, `note?` and `category?`; editing or deleting a spend replies `unsupported`.
- habits: `id`, `name`, `startDate`, `enabled`, `order`, `daysOfWeek`, `doneToday`, `canTapToday`, `doneDays`, `elapsedDays`. Upsert takes `id` with `doneToday` and/or `name`; `name` alone adds a habit, and past the phone's limit it replies `busy`.
- notes: `id` (the note's file name), `text`, `updated` (ms)

Deep mode on the desktop: while `deep.state.active`, the desktop holds back mirrored notifications and blocks the apps and sites the person chose on the desktop.

### `assistant`, `chats`

| t | From | Fields |
|---|---|---|
| `assistant.ask` | desktop, request | `text` or `choice` (the `id` of a choice from the last answer) -> `assistant.delta` events, then `ok` with `text`, `failed`, `choices?: [{id, label, detail?}]`, `sources?: string[]` (links). One running talk per computer, so `chatId` is ignored. |
| `assistant.delta` | phone | `re`, `text` (appended) |
| `chats.list` | desktop, request | -> `chats: [{id, title, updated}]` |
| `chats.get` | desktop, request | `chatId` -> `chatId`, `title`, `messages: [{role: "user"\|"assistant", text, time}]` |
| `chats.send` | desktop, request | `chatId?` (new chat if absent), `text` -> streams `assistant.delta` with `re` = this request id, final `ok` with `chatId`, `title`, `text` |

The assistant runs on the phone with the phone's tools and login. The desktop never holds the person's AI credentials.

### `screen` (mirror only, no control)

| t | From | Fields |
|---|---|---|
| `screen.start` | desktop, request | `maxSize?` (long side px, default 1280) | The phone asks for screen capture consent on the phone itself. Reply `ok` with `stream`, `width`, `height`, `codec: "avc"` once capture runs, or `err denied`. |
| `screen.stop` | both | | |

Video stream chunks: H.264 Annex-B access units, each chunk prefixed with an 8-byte header: 1 byte flags (bit 0 = key frame, bit 1 = codec config), 7 bytes big-endian presentation time in microseconds. An access unit larger than one chunk continues in the next chunks with flags bit 7 set. Every chunk but the last of an access unit is filled to the 60 000-byte limit, so a shorter chunk tells the desktop the unit is complete. The desktop decodes with WebCodecs `VideoDecoder`.

## Feature group names for `hello.features`

`notifications`, `otp`, `sms`, `calls`, `clipboard`, `files`, `links`, `photos`, `device`, `media`, `apps`, `deep`, `profiles`, `sync`, `screentime`, `assistant`, `chats`, `screen`.
