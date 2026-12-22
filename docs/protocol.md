# The CalmOS protocol

How a CalmOS phone and a CalmOS computer talk, on every route. Start here. Each part links to the file with its full detail; where this page and a detail file disagree, the detail file wins and this page gets fixed.

| File | Holds |
|---|---|
| [protocol.md](protocol.md) (this page) | The layers, the routes, security, and every message by name |
| [companion-protocol.md](companion-protocol.md) | v1 in full: discovery, dialing, pairing, framing, streams, and each feature's messages and rules |
| [companion-protocol-relay.md](companion-protocol-relay.md) | The relay: Google sign-in, your devices, pairing over the relay, rooms, regions, the WebSocket wire |
| [relay-benchmarks.md](relay-benchmarks.md) | Measured speed: encryption, Wi-Fi vs Tailscale vs the relay, Cloudflare from India |
| [companion-protocol-remote.md](companion-protocol-remote.md) | The phone as a remote (`remote`) and Nearby over Bluetooth (`proximity`) |
| [companion-protocol-unlock.md](companion-protocol-unlock.md) | Unlock, sudo and macOS admin prompts with the phone |
| [agents.md](agents.md) | AI agents using the phone through the computer (`agent.*`) |

## The idea

One protocol, many routes. Every route carries the **same bytes**: a Noise-encrypted stream of frames. What changes from route to route is only how the two devices reach each other. So a feature written once works on the USB cable, the same Wi-Fi, Tailscale and the relay alike, and a new route needs no change to any feature.

```
 ┌──────────────────────────────────────────────────────────────┐
 │ 5  Features      notif.*, sms.*, screen.*, control.*, ...    │  JSON messages and streams
 │ 4  Envelope      requests, replies, events, streams, acks    │
 │ 3  Plaintext     0x01 JSON, 0x02 stream chunk, 0x03/0x04 ... │
 │ 2  Encryption    Noise_XX_25519_AESGCM_SHA256                │  end to end, always
 │ 1  Framing       2-byte length + Noise message               │
 │ 0  Route         USB cable | same Wi-Fi | Tailscale | relay  │  a byte pipe
 └──────────────────────────────────────────────────────────────┘
```

Layers 1 to 5 are identical on every route. Layer 0 is a reliable, ordered byte pipe: a TCP connection, or for the relay a WebSocket whose binary messages are joined into one stream.

## Roles

- The **phone** (CalmOS, Kotlin, `app/`) is the Noise **responder**. It listens; it never dials.
- The **computer** (`apps/desktop`, Electron + TypeScript) is the Noise **initiator**. It finds the phone, dials every route it knows side by side, and keeps the first whose handshake proves the right phone.
- The **relay** (`apps/relay`, a Cloudflare Worker) is neither. It joins two WebSockets and passes bytes. It holds no keys.

A computer can have several phones, and a phone several computers. Each pair is its own session.

## Routes

| Route | Shown as | How the computer finds the phone | Byte pipe | Used when |
|---|---|---|---|---|
| USB cable | `USB cable` | `adb` sees the phone plugged in with USB debugging on | TCP through `adb forward` to the phone's port 47811 | Always first while plugged in |
| Same Wi-Fi | `Same Wi-Fi` | mDNS (`_calmos._tcp`), a sweep of the subnet, the phone's own Wi-Fi addresses from `hello`, Tailscale's direct address | TCP to port 47811 | Both on one network |
| Tailscale | `Tailscale` | tailscaled's peer list (Android peers) | TCP to the phone's tailnet address, port 47811 | Both on one tailnet, away from each other |
| Relay | `Relay` | The account's device list: both are signed in with the same Google account, and the computer calls the phone into their room | WebSocket to the relay, joined to the phone's own WebSocket in that room | Both signed in with the same Google account, no other route works |

**Bluetooth** is not a route for data. The phone's Nearby beacon (a rotating BLE token) only tells the computer the phone is close by: it dials at once, and it can lock the computer when the phone walks away. See [companion-protocol-remote.md](companion-protocol-remote.md).

### Picking a route

The computer dials every known route at once, staggered so the best route gets a head start:

```
t=0      USB cable
t=0.5s   same Wi-Fi addresses, 250 ms apart    (at once if the cable failed)
t=1.5s   Tailscale                             (at once if every Wi-Fi address failed)
t=2.5s   relay, 1.5 s after Tailscale          (at once if every other route failed or there is none;
                                               only while the phone is in the account's device list)
```

Away from home (no saved Wi-Fi address is on this network), Tailscale starts at once, and so does the relay when there is no Tailscale address.

The first handshake that proves the right phone (its static key) wins. Every other try is dropped before its last handshake message, so the phone only ever sees one session. Exact timings: Paths in [companion-protocol.md](companion-protocol.md).

Once connected, the computer keeps looking for a better route and moves the session there: to the cable when plugged in; from Tailscale or the relay to the same Wi-Fi when the phone shows up there; from the relay to Tailscale. A move is a new session on the new route, then the old one closes. A move waits while the session is busy with something a close would end (a screen share, its consent prompt, a recording, the live camera). A lost route (a pulled cable, a network the computer left, a closed socket, a ping timeout) ends the session at once, and the computer dials again.

## Identity and pairing

- Each device makes one **static X25519 key pair** on first use. The private key never leaves the device: on the phone it is sealed by a non-exportable Android Keystore key; on the computer by Electron `safeStorage` (Keychain, DPAPI, libsecret).
- A device's **fingerprint** is the first 8 bytes of SHA-256(static public key), in hex.
- **Pairing** swaps public keys once, and the person confirms it: both screens show the same 6-digit code, made from the handshake hash, and the person taps Pair. On the same Wi-Fi (or cable) the phone's Pair a computer page must be open; with a QR code, the code proves the phone scanned this computer's screen. Over the relay, two devices signed in with the same Google account pair from anywhere: the person taps Pair on one, and the other asks. After pairing, each side accepts a session only from the exact key it paired with, on every route.
- A device's static public key is its identity on every route, so a paired phone is the same phone on the cable, the Wi-Fi, Tailscale and the relay, with nothing more to confirm.

Details: Encryption and Pairing by QR code in [companion-protocol.md](companion-protocol.md), and Pairing over the relay in [companion-protocol-relay.md](companion-protocol-relay.md).

## Encryption

Every session, on every route, runs **`Noise_XX_25519_AESGCM_SHA256`** (Noise spec revision 34), prologue `calmos-companion-v1`. It is the same family WhatsApp uses: Curve25519 keys, AES-GCM, SHA-256.

**The handshake** (3 messages, 1.5 round trips):

```
computer -> phone   e                      fresh ephemeral key
phone -> computer   e, ee, s, es           phone's ephemeral, its static key (encrypted), proof
computer -> phone   s, se                  computer's static key (encrypted), proof
```

Each side mixes three Diffie-Hellman results (ephemeral-ephemeral, ephemeral-static, static-ephemeral) into the keys. That gives:

- **Mutual authentication.** Each side proves it holds the private key the other paired with. Nobody in between (the Wi-Fi, Tailscale, the relay) can pretend to be either side.
- **Forward secrecy.** The ephemeral keys are new for every session and thrown away after it. A static key stolen later does not open a recorded session.
- **Hidden identities.** The static public keys travel encrypted, so an onlooker, the relay included, never learns them.
- **Two session keys**, one per direction, 256-bit AES-GCM. Each message has a 64-bit counter nonce, so a replayed, dropped, reordered or changed message fails to decrypt, and the session closes.

**Why these primitives.** The work is time-sensitive (a screen share, typing into the phone), so the keys must be cheap to use and still far out of reach of an attacker:

| Part | Choice | Strength | Cost on the computer (i7-13620H, measured) | Cost on a phone (ARMv8 with AES instructions, typical) |
|---|---|---|---|---|
| Key agreement | X25519 | ~128-bit security, 32-byte keys | 21 us per Diffie-Hellman; a whole handshake about 0.11 ms of CPU a side | well under 1 ms per handshake |
| Encryption | AES-256-GCM | 256-bit key, 128-bit tag | 15 us to seal a 64 KiB frame (about 4 GB/s), 12 us to open it; under 1 us for a tap or a key | about 1 to 2 GB/s |
| Hash | SHA-256 | 256-bit | negligible | negligible |

So encryption adds microseconds where the network adds milliseconds: the relay's extra hop costs a thousand times more than all the cryptography. Measured with `apps/desktop/bench/noise-bench.ts`; see [relay-benchmarks.md](relay-benchmarks.md). Keys come from the operating system's secure random source. A session closes and starts over before its nonce counter could ever wrap.

## Framing

On every route the byte stream is a run of frames: a **2-byte big-endian length**, then a **Noise message** (at most 65 535 bytes). During the handshake the messages are the three above; after it, each is a transport message: AES-GCM ciphertext and its 16-byte tag.

On the relay, the same bytes travel as WebSocket binary messages, joined in order on arrival, with a 4 MiB ack window standing in for TCP's back-pressure ([companion-protocol-relay.md](companion-protocol-relay.md)).

## Plaintext

The first byte of every decrypted transport message is its kind:

| Kind | Meaning |
|---|---|
| `0x01` | A JSON message (UTF-8), or the last piece of one split with `0x03`. |
| `0x02` | A stream chunk: 4-byte big-endian stream id, then raw bytes (at most 60 000 per chunk). |
| `0x03` | A piece of a JSON message too big for one frame; the receiver joins pieces until the `0x01` (or `0x04`) that ends it. At most 16 MB in all. |
| `0x04` | Like `0x01`, but the joined body is raw DEFLATE. Sent only to a side whose `hello` lists `zjson`. |

## Envelope

Every JSON message is `{"t":"<type>", ...fields}`.

- A **request** carries an integer `id`, unique per sender per session. Its answer is `{"t":"ok","re":<id>,...}` or `{"t":"err","re":<id>,"code":"<code>","msg":"<plain words>"}`.
- A message with no `id` is an **event** and gets no answer.
- Error codes: `denied` (a permission or switch is off, or the route does not allow it), `unsupported` (not on this device or build), `not_found`, `busy`, `failed`.
- An unknown `t` is ignored (logged once), so either side can ship a new message first. A side uses a feature only when the other side's `hello` lists it.
- Times are Unix milliseconds. Small images (under 64 KB) travel as base64 in `data`; anything bigger goes as a stream.
- Field names never reuse `id` or `re`: a request names its target as `chatId`, `photoId`, `itemId` and so on.

## Streams

Files, photos, the screen, sound, the camera and the mic move as streams beside the JSON messages.

- A stream is announced by a JSON message carrying `"stream": <id>`. The computer picks odd ids, the phone even.
- Chunks are kind `0x02`. A stream ends with `{"t":"stream.end","stream","sha256"}` or `{"t":"stream.cancel","stream"}`.
- **Back-pressure:** the receiver sends `{"t":"stream.ack","stream","bytes"}` with its running total; the sender keeps at most 4 MB unacknowledged, or, between sides that list `fineAck`, about two round trips of the link, learned from the acks. Live video is acked every 32 KB to a computer that lists `liveAck`, so the phone sees within a frame or two when the link falls behind and lowers the bit rate (`adaptiveBitrate`). This is what keeps a screen share smooth on a slow route such as the relay.
- JSON may overtake queued chunks, so a tap or a reply never waits behind a file.

Details: Plaintext inside a transport message in [companion-protocol.md](companion-protocol.md).

## The session

After the handshake (with `mode:"connect"`, or right after `pair.ok`):

| Type | From | What |
|---|---|---|
| `hello` | both | First message. `v:1`, `app` (version), `features` (what this side can do now). The phone adds `usage` and `lan`. Either side adds `relay` (its relay account id) while signed in to the relay. Sent again whenever the features change. |
| `ping` / `pong` | both | Keepalive. The computer pings every 10 s, or every 60 to 120 s on an idle link when both list `slowPing`; each side drops a session that went silent. |
| `unpair` | both | Forget each other and close. |
| `lan` | phone | The phone's Wi-Fi addresses changed: the same list as `lan` in hello, so a computer on that Wi-Fi moves there at once. |
| `appearance` | phone | Theme, ink colour and font, so the computer matches the phone. |
| `pair.ok` / `pair.no` | both | Pairing only: the person confirmed, or cancelled. |
| `stream.ack` / `stream.end` / `stream.cancel` | both | Streams, above. |

## What works on which route

Every feature works on every route, except where a route says otherwise:

| Feature | USB cable | Same Wi-Fi | Tailscale | Relay |
|---|---|---|---|---|
| Pairing | yes | yes | yes | yes (same Google account; the other device asks) |
| Everything in the message list below | yes | yes | yes | yes |
| Unlock with phone (`unlock.ask`) | yes | yes | no | no |
| Screen share, phone as mic or headset | best | good | good | works, with more delay |

Unlock is limited on purpose: it needs the phone in the same room (Nearby at Close by strength, an under-50 ms round trip), and a route that reaches the other side of the world says nothing about that.

## Every message

Grouped by the feature name a side lists in `hello.features`. **From** says who sends it; *request* means it carries an `id` and gets an answer, *event* means it does not. The detail file holds each one's fields and rules.

### `notifications` ([companion-protocol.md](companion-protocol.md))

| Type | From | What |
|---|---|---|
| `notif.posted` | phone, event | A notification was posted or updated. |
| `notif.removed` | phone, event | A notification went away. |
| `notif.list` | computer, request | All current notifications. |
| `notif.dismiss` | computer, event | Dismiss one on the phone. |
| `notif.reply` | computer, request | Answer one with text (its inline reply). |
| `notif.action` | computer, request | Press one of its buttons. |
| `notif.open` | computer, request | Open it on the phone as a tap would. |
| `notif.image` | computer, request | One of its pictures (sender photo, big picture). |
| `app.icon` | computer, request | An app's icon. |
| `live.state` | phone, event | Ongoing activities (rides, deliveries, timers): the whole list on each change. |

### `otp`

| Type | From | What |
|---|---|---|
| `otp` | phone, event | A sign-in code arrived by text, ready to paste on the computer. |

### `sms`, `mms`, `readSync` (full build only for sending)

| Type | From | What |
|---|---|---|
| `sms.threads` | computer, request | Conversation list. |
| `sms.messages` | computer, request | Texts in one conversation, newest first, paged. |
| `sms.send` | computer, request | Send a text. |
| `mms.send` | computer, request | Send a picture or group text, with attachments as streams. |
| `sms.new` | phone, event | A text came in or went out. |
| `sms.thumb` | computer, request | A small picture of an attachment. |
| `sms.part` | computer, request | An attachment in full, as a stream. |
| `sms.read` | computer, request / phone, event | Mark a conversation read on the phone; the phone says which ones were read there. |

### `calls`, `contacts`, `calllog`

| Type | From | What |
|---|---|---|
| `call.state` | phone, event | Ringing, active or idle, with the caller. |
| `call.answer` / `call.decline` | computer, request | Answer or decline the ringing call. |
| `call.dial` | computer, request | Call a number from the phone, from SIM `sim` (`1`, `2` or a carrier) when given. Refused before calling when the phone asks which SIM each time and no `sim` came. -> `sims` (`slot`, `label`), `sim` used, `placed` (the call went active within 4 s; missing when the phone can't tell). |
| `contacts.search` | computer, request | Find contacts by name or number. |
| `contacts.list` | computer, request | The whole contact list, or `unchanged` since a revision. |
| `contacts.changed` | phone, event | The contact list changed. |
| `calllog.list` | computer, request | Call history, paged (full build). |
| `calllog.changed` | phone, event | The call log changed. |

### `clipboard`, `files`, `links`, `photos`

| Type | From | What |
|---|---|---|
| `clip.set` | both, event | The other side's clipboard text (`clipimage` / `clipjpeg` for pictures). |
| `file.offer` | both, event | A file follows as a stream; the receiver saves it to Downloads. |
| `link.open` | both, event | Open a link on the other side. |
| `photos.recent` | computer, request | Recent photos and videos, paged. |
| `photos.thumb` | computer, request | A photo's thumbnail. |
| `photos.get` | computer, request | A photo or video in full (or a byte range), as a stream. |

### `device`, `system`, `clock`, `glance`

| Type | From | What |
|---|---|---|
| `device.status` | phone, event (and request) | Battery, charging, ringer, Do Not Disturb, network. |
| `ringer.set` | computer, request | Normal, vibrate or silent. |
| `dnd.set` | computer, request | Do Not Disturb on or off. |
| `device.volume` | computer, request | Media volume up, down (a notch: a fifteenth of the phone's scale) or to a level. -> `level`, `max`, `was`. |
| `find.ring` | computer, request | Ring the phone loudly until found. |
| `device.glance` | computer, request | Next alarm, steps, screen time, battery, deep mode at a glance. |
| `system.run` | computer, request | A phone action from the Ask bar (torch, Wi-Fi panel, ...). |
| `clock.set` | computer, request | Set an alarm or a timer. |

### `media`

| Type | From | What |
|---|---|---|
| `media.state` | phone, event | What plays on the phone, with artwork. |
| `media.control` | computer, request | Play, pause, next, previous, seek. |

### `apps`, `appsChanged`, `launcher`

| Type | From | What |
|---|---|---|
| `apps.list` | computer, request | Installed apps. |
| `app.open` | computer, request | Open an app, or one of its shortcuts. |
| `app.shortcuts` | computer, request | An app's shortcuts. |
| `apps.changed` | phone, event | An app was installed, removed or changed. |
| `launcher.caps` | computer, request | Which of the home screen's own pages can open now. |
| `launcher.open` | computer, request | Open one of those pages on the phone. |

### `deep`, `profiles`, `sync`, `screentime`

| Type | From | What |
|---|---|---|
| `deep.state` | phone, event (and request) | Deep mode on or off, with its goal and end. |
| `deep.start` / `deep.end` | computer, request | Start or end deep mode on both. |
| `profile.state` | phone, event | The active profile and the list. |
| `profile.set` | computer, request | Switch profile. |
| `sync.list` / `sync.upsert` / `sync.delete` | computer, request | Tasks, spends and habits, kept in step. |
| `sync.changed` | phone, event | A synced list changed on the phone. |
| `screentime.days` | computer, request | Per-app screen time for the last days. |

### `assistant`, `chats`

| Type | From | What |
|---|---|---|
| `assistant.ask` | computer, request | Ask the phone's assistant; the answer streams as `assistant.delta`. |
| `assistant.delta` | phone, event | The next piece of an answer. |
| `chats.list` / `chats.get` | computer, request | The phone's chats and one chat's messages. |
| `chats.send` | computer, request | Send a message (with attachments) in a chat. |
| `chats.step` | phone, event | A thinking or tool step while an answer is made. |
| `chats.thumb` / `chats.file` | computer, request | An attachment's thumbnail, or the file as a stream. |

### `screen` (and `screenResume`, `mirror.audio`, `mirror.statusBar`, `mirror.protection`, `interactiveVideo`, `mirrorTests`)

| Type | From | What |
|---|---|---|
| `screen.start` | computer, request | Share the phone's screen; the phone asks the person, then streams H.264. |
| `screen.stop` | both, event | End the share. |
| `screen.resume` | computer, request | Take back a share held after a short drop. |
| `screen.key` | computer, request | Send a key frame now (the picture was lost). |
| `screen.set` | computer, request | Change size, bit rate, pause, low delay, stats. |
| `screen.state` | phone, event | Whether the picture can show now (and paused). |
| `screen.audio.set` | computer, request | The phone's sound on the computer, on or off. |
| `screen.audio` | phone, event | The phone's sound stream started or stopped. |
| `screen.audio.mute` | phone, event | Whether the phone itself went quiet. |
| `screen.stats` | phone, event | Bit rate, frames, delay, every 2 s when asked. |
| `screen.nudge` | phone, event | Keeps the phone's Wi-Fi awake while controlled. |
| `screen.statusBar` | phone, event | Clock, battery and signal for the mirror's status bar. |

### `control`, `typing`, `pinch`

| Type | From | What |
|---|---|---|
| `control.gesture` | computer, request | A tap, long press or swipe on the mirror. |
| `control.touch` | computer, request then events | A live drag, piece by piece. |
| `control.pinch` | computer, request then events | A live two-finger pinch. |
| `control.text` | computer, request | Type text into the focused field. |
| `control.key` | computer, request | A key: backspace, enter, arrows, ... |
| `control.input` | computer, request | What the computer's keyboard typed since last time, in order. |
| `control.nav` | computer, request | Back, home, recents, notifications, quick settings, lock. |
| `control.state` | phone, event | Control is off for this share (and why). |

### `camera`

| Type | From | What |
|---|---|---|
| `camera.capture` | computer, request | Take a photo or scan a document on the phone; it comes back as a file. |
| `camera.start` | computer, request | The phone as a live camera (webcam), streamed as H.264. |
| `camera.set` | computer, request | Front or back, torch. |
| `camera.key` | computer, request | Send a key frame now. |
| `camera.state` | phone, event | Rotation, facing, torch. |
| `camera.stop` | both, event | End it. |

### `mic`, `headset`

| Type | From | What |
|---|---|---|
| `mic.start` | phone, request | The phone's mic streams to the computer (PCM, 48 kHz). |
| `mic.state` | phone, event | A held mic was set to stay on. |
| `mic.stop` | both, event | End the mic. |
| `mic.ask` | computer, request | The computer asks the phone to start or stop its mic. |
| `headset.start` | computer, request | The computer's sound plays on the phone (PCM, stereo). |
| `headset.call` | phone, event | A call started or ended on the phone (pause for calls). |
| `headset.stop` | both, event | End it. |
| `headset.ask` | phone, request | The phone asks the computer to start or stop. |

### `phonefiles`, `filesSearch`, `filesManager`, `filesReplace`, `filesRange` (full build)

| Type | From | What |
|---|---|---|
| `files.roots` | computer, request | Storage roots, with free space. |
| `files.list` / `files.stat` | computer, request | A folder's entries, or one entry. |
| `files.search` | computer, request | Find files by name. |
| `files.get` | computer, request | A file (or a byte range), as a stream. |
| `files.put` | computer, request | Upload a file, as a stream. |
| `files.mkdir` / `files.rename` / `files.delete` | computer, request | Make, rename, delete. |
| `files.move` | computer, request | Move files and folders into another folder. |
| `files.replace` | computer, request | What just arrived takes the name of an older file, which goes to the Trash. |
| `files.trash` / `files.trashed` / `files.restore` / `files.trashEmpty` | computer, request | The Trash: put in, list, put back, delete for good. |
| `files.recent` / `files.usage` / `files.thumb` | computer, request | The newest files, what takes the space, a small picture of one. |

### `remote`, `proximity` ([companion-protocol-remote.md](companion-protocol-remote.md))

| Type | From | What |
|---|---|---|
| `remote.state` | phone, request | What the computer can do now, and its volume. |
| `remote.control` | phone, request | Media keys, volume, lock, slides on the computer. |
| `proximity.key` | computer, request | The key for the phone's Nearby beacon. |
| `proximity.changed` | phone, event | The beacon key changed; ask again. |

### `unlock`, `sudo` ([companion-protocol-unlock.md](companion-protocol-unlock.md))

| Type | From | What |
|---|---|---|
| `unlock.setup` / `unlock.forget` | computer, request | Hand the phone its half of the unlock secret, or drop it. |
| `unlock.ping` | computer, request | Time a round trip (must be under 50 ms). |
| `unlock.ask` | computer, request | Unlock now: the phone signs and answers with its half. USB cable or same Wi-Fi only. |
| `unlock.result` | computer, event | Whether it worked. |
| `unlock.auth` | computer, request | Answer one of macOS's own administrator prompts with a fingerprint (macOS, with Unlock set up). |
| `sudo.key` / `sudo.ask` | computer, request | Approve an admin command with a fingerprint. |

### `agents` ([agents.md](agents.md))

| Type | From | What |
|---|---|---|
| `agent.start` / `agent.end` | computer, request | Start or end an AI agent's session on the phone. |
| `agent.screen` | computer, request | The screen as a list of elements. |
| `agent.act` / `agent.batch` | computer, request | Tap, type, scroll, keys; one step or several. The action `pinch` (`zoom` `in` or `out`, round an element, `x`, `y` or the screen's middle) is only on phones whose `agent.start` lists the act `pinch`. |
| `agent.open` | computer, request | Open an app. |
| `agent.screenshot` | computer, request | A JPEG of the screen. |
| `agent.ask` | computer, request | Wait for something, or hand a step to the person. |
| `agent.actions` | computer, request | `pkgs` (up to 5) and an optional `query`: each app's actions an agent can start in one step: built-in recipes (`r.`), its launcher shortcuts (`s.`, only while CalmOS is the home app, else `shortcuts: "home"`) and its read-only App Actions capabilities (`c.`, `unverified` until one has started). An app not installed has `missing`; a payment or locked app has `allowed: false` and `why`. `agent.act` and `agent.batch` take the step `app_action` (`pkg`, `id`, `params`), which starts one, and `open` answers with an `actions` count. Phones whose `agent.start` lists the act `appActions`. |
| `agent.draw` | computer, request | `marks` (up to 12) and `clear?`: the agent's pointer (Show pointer in Settings > Labs) draws each mark for the person to see, and the marks stay until `clear`, the agent's next action or `clear_ms` (ms, default 15000, at most 600000; 0 keeps them) on phones whose `agent.start` lists the act `drawClears`. A mark has a `kind` and is placed by an element (`i`, `snap`, `was`, found again as a tap finds it) or in screen pixels: `circle` `x`, `y`, `r`; `box`, `highlight`, `underline`, `strike` (through the middle) and `spotlight` (the rest of the screen dims; a new spotlight replaces the last) `x`, `y` (top left), `w`, `h`; `arrow` `x1`, `y1` to its tip `x2`, `y2`; `line` `x1`, `y1`, `x2`, `y2`; `path` `points` (2 to 200 `[x, y]`); `badge` `text` (up to 3 characters, such as a step's number) beside the element (left of it, level with its middle; else right of it; else on its top left corner) or centred on `x`, `y`, `size` dp wide (16 to 160, default 28); `tick` and `cross` (green and red unless `color` says) on the element's top right corner, centred on `x`, `y`, or else big in the middle of the screen, `size` dp wide (default 40, 96 in the middle); `text` `text` (up to 200 characters, `\n` between lines) at `size` dp (12 to 160, default 32), just above the element (below when there's no room), centred on `x`, `y`, or else on the screen. Each may have `color` (`red`, `orange`, `yellow`, `green`, `blue`, `purple`, `pink`, `white`, `black` or `#RRGGBB`; the agent's colour when missing), `width` (dp, 1 to 24, default 4) and `id` (up to 40 characters; a mark drawn with the same `id` replaces it). Marks are kept on the screen; one wholly off it is refused. `clear: true` wipes what is drawn first; with no `marks` it only wipes. -> `done`, `drawn` (marks), `ms.act`, once the pointer has drawn them; no settle and no screen, since drawing leaves the app as it was. `failed` names the mark that can't be drawn ("Mark 2 (arrow) needs x1, y1, x2, y2 or an element"), and comes while Show pointer is off, the phone is locked or its screen off, or the pointer has stepped aside for the person, and when another agent's action cleared the drawing before its last mark was drawn; `busy` while an Allow question is up. `done` comes only once every mark is drawn: the phone waits for the longest request it takes (about 36.5 s), under the computer's 45 s. Phones whose `agent.start` lists the act `draw`; `underline`, `strike`, `spotlight`, `badge`, `tick` and `cross` only on phones that also list `draw2`. |
| `agent.cue` | computer, request | `cue`: `done` (a result the computer checked holds, such as a timer running: the pointer pops a check) or `carry` with `text` (the computer put text on the clipboard: it rides the pointer until pasted). Only for the pointer, so the computer doesn't wait on it or fail on it. -> `done`. Phones whose `agent.start` lists the act `cue`. |
| `agent.pointer_test` | computer, request | Only when the person asks to see the pointer's motions: `motions`, names or `all`, each played as animation alone, nothing on the phone touched. -> `on` (Show pointer is on; off, nothing plays), `calm` (Remove animations is on), `results` (`motion`, `played`, `why` when not), `unknown` (names it doesn't know), `motions` (every one). Phones whose `agent.start` lists the act `pointer_test`. |
| `agent.timers` | computer, request | One clock app's timer-like notifications now, ongoing ones included, so a timer can be checked as running; lists nothing, with `off`, while notifications aren't shared with computers or that app is turned off for them; refused while the phone is locked (phones whose `agent.start` lists the act `timers`). |

## Versions and compatibility

- The protocol is `v:1`. Everything new is added so that older peers keep working: new message types are ignored by peers that do not know them, new fields are optional, and a side uses a feature only when the other lists it in `hello.features`.
- A change to this protocol goes in its own `docs(protocol): ...` commit, and both apps follow it.
- The relay is a new route, not a new protocol: a phone or computer without relay support still works over every other route.
