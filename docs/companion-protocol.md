# CalmOS companion protocol, v1

How the phone (CalmOS, Kotlin) and the desktop app (`apps/desktop`, Electron + TypeScript) talk. Both sides implement this file. If something here turns out wrong, change it in a separate `docs(protocol): ...` commit and say so in the PR.

## Paths

- Same network: the phone advertises `_calmos._tcp` with Android NSD. TXT records: `id` (phone key fingerprint), `name`. The desktop browses it with Bonjour/mDNS.
- Tailscale: the desktop reads `tailscale status --json` (on macOS from the app bundle `/Applications/Tailscale.app/Contents/MacOS/Tailscale`, then `/usr/local/bin` and `/opt/homebrew/bin`, always with `TAILSCALE_BE_CLI=1` so the app binary runs as the CLI when CalmOS was opened from Finder) and treats online peers with `OS == "android"` as candidates on their first `TailscaleIPs` entry.
- USB cable: when the phone is plugged in with USB debugging on and the desktop has `adb` (Android platform-tools), the desktop forwards a local port to the phone's link port with `adb -s <serial> forward tcp:0 tcp:47811` (reusing a forward `adb forward --list` already shows) and dials `127.0.0.1:<that port>`. It looks for `adb` in `$ANDROID_HOME` / `$ANDROID_SDK_ROOT`, Android Studio's SDK (`~/Library/Android/sdk` on macOS, `%LOCALAPPDATA%\Android\Sdk` on Windows, `~/Android/Sdk` on Linux), Homebrew (`/opt/homebrew/bin`, `/usr/local/bin`), `/usr/bin`, then `PATH`; it never downloads it, and without it nothing changes. It polls `adb devices -l` every 3 s and counts only devices in state `device` on a cable (not wireless debugging, not an emulator). Each forwarded port gets a handshake peek, like the sweep's, so the cable is matched to a phone by its key, never by the cable alone; the real session runs the full Noise_XX handshake over it like any other address. Nothing on the wire changes, so old phones and old computers work as before. The phone needs nothing new: it listens on all interfaces, loopback included, and only labels a session from its loopback as `USB cable`.
- Relay: not in v1.

The phone listens on TCP port **47811** on all interfaces. The desktop dials. After pairing, the desktop remembers every address that worked plus the Tailscale name, tries them all side by side, and keeps the first that completes a handshake. The phone's USB address goes first; Wi-Fi follows 500 ms later, or at once when the cable failed (a pulled cable). Same Wi-Fi addresses then go, each 250 ms after the one before (at once when the one before failed), with 2 s to connect; Tailscale addresses follow 1 s after the first, or as soon as every Wi-Fi address failed, with 4 s to connect, and hold off a little longer while a Wi-Fi address that connected is mid-handshake. The desktop sends msg 3 only on the first address whose msg 2 carries the right key and drops the others before msg 3, as a sweep peek does, so the phone only ever sees one session. A phone with no Tailscale name yet (paired on the same Wi-Fi, as QR pairing nearly always is) is also tried at every online Android tailnet peer no other paired phone claims; the handshake checks its key, and the name of the peer that answers is remembered. Pairing the same phone again keeps the addresses and Tailscale name it had. When `tailscale status --json` shows the phone's own tailnet peer reached directly (`CurAddr`) at a private IPv4 address on one of the computer's own subnets, that address (port 47811) is dialed as a same-Wi-Fi address too, so the phone is found on the same Wi-Fi even where mDNS is blocked; the handshake checks its key. It is only dialed when the phone is away, never to move a running session. Retry backoff: 2 s, doubling, max 60 s. Retry immediately when the desktop's network changes (checked every second, acted on once the new addresses held for a second), when it wakes from sleep, and when discovery newly sees the phone (mDNS, the sweep or the tailnet). While every paired phone is connected over the same Wi-Fi, the desktop sweeps its subnet every 5 minutes instead of every 30 s, and it never peeks a phone it is connected to, on the Wi-Fi, the tailnet or the cable. A Wi-Fi or Tailscale session moves to the cable as soon as the phone is plugged in (the cable is dialed beside the running session, which closes once the new one is up). A cable session whose device leaves `adb devices` is closed at once and the phone is dialed again right away, so it is back on Wi-Fi within a few seconds of the unplug. These moves to a better route (Tailscale to the same Wi-Fi, Wi-Fi or Tailscale to the cable) are a choice, so the desktop holds them while the session is busy with something the phone ends when its session closes: a `screen.start` waiting on the phone's share prompt, a running screen share or recording of it, or a `camera.start` or live camera stream. The held move is made, if that route is still better, within a second of the last of those ending. A closed socket, a ping timeout, a pulled cable or a network the computer left still end the session at once.

Settings on both sides show which path is in use: `USB cable` (loopback on the phone, an adb forward on the computer), `Same Wi-Fi` (private LAN address) or `Tailscale` (100.64.0.0/10 or `fd7a:115c:a1e0::/48`). A phone on several routes is one entry in the desktop's Add a phone list, labelled with each route (`USB cable + Same Wi-Fi`).

## Encryption

Every connection runs **`Noise_XX_25519_AESGCM_SHA256`** exactly as in the Noise spec (revision 34), prologue = ASCII `calmos-companion-v1`. Both implementations must pass the official cacophony test vectors for that protocol name before talking to each other.

- Each device has one static X25519 key pair made on first use.
  - Phone: the private key is stored encrypted by a non-exportable AES-GCM key in the Android Keystore (`calmos_companion_wrap`). The public key and ciphertext live in app files.
  - Desktop: the private key is encrypted with Electron `safeStorage` (macOS Keychain, Windows DPAPI, Linux Secret Service via libsecret or KWallet). If `safeStorage.isEncryptionAvailable()` is false on Linux, refuse to pair and say why; never store the key in plain text.
- Fingerprint of a device = lowercase hex of the first 8 bytes of SHA-256(static public key).
- Framing on TCP: every Noise message (handshake or transport) is sent as a 2-byte big-endian length followed by the message. Max message 65535 bytes.
- Handshake payloads (JSON, UTF-8, inside the Noise messages):
  - msg 1 (desktop -> phone): empty.
  - msg 2 (phone -> desktop): `{"name":"Pixel 9","platform":"android","pairing":true|false,"pairingLeftMs":95000}`. `pairing` is true while the phone's pairing screen is open. `pairingLeftMs` (optional, newer phones) is how long that window stays open; the desktop counts down with it under the code. Without it the desktop counts down its own 2 minutes.
  - msg 3 (desktop -> phone): `{"name":"Vaibhav's MacBook","platform":"macos|linux|windows","mode":"pair"|"connect"}`.
- After the handshake:
  - `mode:"connect"`: the phone closes the socket unless the desktop's static key is paired. The desktop closes unless the phone's static key matches the one it paired with.
  - `mode:"pair"`: allowed only while the phone's pairing screen is open. Both sides compute the **pairing code**: `SHA-256(ASCII "calmos-pair" || h)` where `h` is the final handshake hash; take the first 4 bytes as a big-endian unsigned int, mod 1 000 000, zero padded to 6 digits. Both screens show the code and the other device's name. The person taps **Pair** on the phone. The phone then sends `{"t":"pair.ok","phoneName":"..."}` and both store the peer's static public key, name and platform. The same connection then goes straight on to `hello`, as a `connect` would. If either side closes it instead, the desktop reconnects with `mode:"connect"`. Cancel on either side sends `{"t":"pair.no"}` and closes. The pairing window closes after 2 minutes.

#### Pairing by QR code

The desktop's Add a phone sheet also shows a QR code holding `calmos://pair?v=1&k=<key>&s=<secret>&n=<name>&p=<platform>`: `k` is the desktop's static public key and `s` a fresh 16-byte secret, both base64url without padding; `n` and `p` are percent-encoded. The desktop makes a new secret each time the sheet opens and forgets it when the sheet closes, after 2 minutes (the phone's pairing window), or once a phone has used it: each code pairs at most one phone.

The phone scans it under Settings > Computers > Pair a computer > Scan QR code, opens its pairing window and remembers the key and secret. While it waits, its msg 2 also carries `"qr": hex(HMAC-SHA256(secret, ASCII "calmos-qr-phone" || phone static public key))`. While the code is shown, the desktop dials every phone it can find that it hasn't paired, every 2.5 s. It sends `mode:"pair"` with `"qr": true` in msg 3 only to a phone whose `qr` proof checks out against that phone's static key, and closes the others. The phone accepts it only if the desktop's static key is the scanned `k`, and refuses a `mode:"pair"` without `"qr": true` while a scanned code waits.

Anyone who saw the QR code could scan it too, so the person confirms on the computer instead of the phone. Both sides compute the same 6-digit pairing code as in code pairing. The desktop stops dialing (the code is spent) and asks "Pair with <phone name>?", showing the code; the phone shows the code and waits, with no Pair button of its own. When the person clicks **Pair** on the computer, the desktop sends `{"t":"pair.ok"}`. Only then does the phone store the desktop and answer with its own `{"t":"pair.ok","phoneName":"..."}`, on which the desktop stores the phone. A phone `pair.ok` that comes before the desktop's is refused with `pair.no`. Cancel on either side, the desktop's sheet closing, or the 2-minute limit sends `pair.no` and closes, as in code pairing; the phone then forgets the scanned code, and pairing again means scanning the desktop's new one. Everything after the phone's `pair.ok` is the same as code pairing. Test vector: secret bytes 0..15 and phone key bytes 32..63 give `9c0197ccdad9fe304bf6dce37bb00dcea835bd259a7950038fae188915caaf5a`.
- Transport messages: Noise's own nonce counter, AES-GCM nonce = 4 zero bytes + 8-byte big-endian counter (as the spec says). No rekey in v1. Close and reconnect if the counter would pass 2^63.

### Plaintext inside a transport message

First byte is the kind:

- `0x01` JSON message: the rest is one UTF-8 JSON object (see below).
- `0x02` stream chunk: 4-byte big-endian stream id, then raw bytes (at most 60 000 bytes per chunk).
- `0x03` JSON part: a JSON message too long for one transport message (65 519 bytes of plaintext) is split across `0x03` messages, and the last piece is sent as a normal `0x01`. The receiver joins the pieces in order. A full message is at most 16 MB. Lists such as `notif.list` or `sms.messages` can need this.

Stream ids: the desktop uses odd numbers, the phone even, so they never collide. A stream is always announced first by a JSON message carrying `"stream": <id>`, and ends with `{"t":"stream.end","stream":id,"sha256":"<hex>"}` or `{"t":"stream.cancel","stream":id}`. A file stream (`file.offer`, `photos.get`, `files.get`, `chats.file`) must not run past the `size` it announced: the desktop refuses an offer whose `size` is missing, negative or over 256 GB, and cancels a stream that sends more bytes than announced, deleting the partial file. Back-pressure: the receiver sends `{"t":"stream.ack","stream":id,"bytes":N}` every 1 MB, where `N` is the total received on that stream so far (not since the last ack); the sender keeps at most 4 MB unacknowledged. Order: a JSON message may overtake stream chunks the sender had already queued, so replies, acks and pings are not stuck behind a big transfer, but chunks of one stream stay in order and none comes after its `stream.end` or `stream.cancel`. Chunks of different streams may interleave in any order; the phone sends chunks of live streams (screen video, its sound, camera) ahead of file streams', and both sides keep little of a file queued in front of what is live. A computer that lists `liveAck` in its hello acks live video streams (`screen.start` and `camera.start`) every 32 KB instead, so the phone can tell within a frame or two when it falls behind (see video stream chunks below).

Field names never reuse `id` or `re` for anything but the envelope, so request fields that name a thing are `chatId`, `profileId`, `photoId`, `itemId` and so on. Nested objects may use `id`.

## Messages

Envelope: `{"t":"<type>", ...fields}`. Requests carry an `"id"` (integer, unique per sender per connection). Replies are `{"t":"ok","re":<id>, ...data}` or `{"t":"err","re":<id>,"code":"<code>","msg":"<plain words>"}`. Messages without `id` are events and get no reply. Unknown `t` values are ignored (log once), so either side can ship new messages first.

Error codes: `denied` (Android permission off, or the feature is turned off for this computer, below), `unsupported` (feature not on this device or not built), `not_found`, `busy`, `failed`.

Times are Unix milliseconds. Images are PNG or JPEG, base64 in a `data` field only when under 64 KB, otherwise sent as a stream.

### Session

| t | From | Fields | Notes |
|---|---|---|---|
| `hello` | both | `v:1`, `app` (version string), `features: string[]`, `usage?` (phone only, below) | First message after the handshake. `features` lists what this side can do right now, using the group names below (e.g. `"sms"` only while Settings > Computers > Text messages is on and Android allows it). The phone sends it again whenever a feature or its Share anonymous usage switch changes. |
| `ping` / `pong` | both | | Either side answers `ping` with `pong`. The desktop pings every 10 s (every 20 s before) and drops the connection after 25 s with nothing received, once the phone has answered a ping; a phone that never has (it does not answer before pairing is confirmed) gets 60 s, as before. After the computer slept it pings first and gives the phone another 15 s. While the phone's screen streams to it (`screen.start` or `screen.resume` until the share ends), newer desktops ping every 2 s and drop the connection after 6 s with nothing received (a live stream sends frames all the time), so a dropped share is picked up again within seconds (`screenResume` below); a phone that never answered a ping still gets 60 s. Newer phones send no pings of their own (older ones ping every 20 s) and drop a connection after 60 s with nothing received, which every desktop's pings keep from happening. |
| `unpair` | both | | The other side forgets this device and closes. |
| `appearance` | phone | `theme: "dark"\|"light"`, `ink: "#RRGGBB"`, `font: string` | Sent after hello and on change. The desktop matches the phone's look. `font` is the launcher font's id (`FtwFont.id`, such as `geist`, `figtree`, `jetbrains_mono`, `system`), never its display name. |

#### Per-computer access

The phone keeps, for each paired computer, which feature groups it may use (Settings > Computers, tap a computer). All are on by default, so a pairing made before this existed keeps working as it did. For a computer with a group off, the phone leaves that group's names out of `hello.features` (and sends `hello` again when a switch changes), answers its requests with `err` code `denied`, cancels its streams with `stream.cancel`, and does not send it that group's events. Turning a group off for a connected computer closes the connection so it reconnects with the new list. Message types the phone doesn't map to a group stay open; a new feature gates itself by adding its types to the phone's list (`LinkPermissions`). Picture texts (`mms`) go with text messages, call history (`calllog`) with calls, the home screen's pages (`launcher`) with Open apps, and the phone camera (`camera`), phone control (`control`, with typing, `typing`, and `pinch`) and Nearby (`proximity`) are groups of their own. The phone remote (`remote`) is the computer's feature, with its own switch on the computer, so it is not in the list.

#### Usage stats in `hello`

`usage: {share: bool, id?: string}`. `share` is the phone's Settings > System > Share anonymous usage switch. While it is on, `id` is the phone's PostHog distinct id (an anonymous UUID). The desktop then sends its own usage stats under that id, aliasing its pre-pairing id to it once, so one person's phone and computer count as one. While `share` is false the desktop sends nothing, whatever its own switch says, and it remembers that across restarts until the phone says otherwise or is unpaired. A phone without `usage` (older builds) leaves the desktop on its own switch and its own id; a desktop that does not know the field ignores it.

### Feature group `notifications`

| t | From | Fields |
|---|---|---|
| `notif.posted` | phone | `key`, `pkg`, `appName`, `title`, `text`, `time`, `canReply`, `actions: [{id, title}]`, `messages?: [{sender, text, time}]` (MessagingStyle history), `silent: bool`, `dndSilenced?: bool` (the phone's Do Not Disturb is on and did not let it through; older phones never send it) |
| `notif.removed` | phone | `key` |
| `notif.list` | desktop, request | reply `items: notif.posted[]` |
| `notif.dismiss` | desktop | `key` |
| `notif.reply` | desktop, request | `key`, `text` |
| `notif.action` | desktop, request | `key`, `actionId` |
| `app.icon` | desktop, request | `pkg` -> reply `data` (PNG base64, 96 px) |
| `live.state` | phone | `items: [{key, pkg, appName, title, status, trip: bool, percent?}]`, the whole list on connect and on every change, in the phone's order. Live notifications (a ride, an order, an upload) as home's line shows them; `trip` marks rides and deliveries, `percent` is 0-100 for a progress bar with an end. An older phone never sends it. |

The phone only forwards what it would show itself: the Offers filter, DND hiding and deep mode rules apply first. The one exception is Show during Do Not Disturb (see `device` below): while it applies, what the phone hides with its own hiding still goes to computers, and a snooze that hides it sends no `notif.removed`. Apps turned off under Settings > Computers > Notifications are never forwarded (in `notif.*` or `live.state`); turning an app off sends `notif.removed` for what the computer already shows from it. Ongoing and media notifications are not forwarded as `notif.posted` (live ones go through `live.state`, media through `media.*`). `notif.dismiss`, `notif.reply` and `notif.action` only reach a notification the phone forwarded and would still forward now; any other key answers `not_found` (and `notif.dismiss` does nothing).

#### Richer notifications

Newer phones add optional fields to every `notif.posted` (and `notif.list` item). Older computers ignore them; a computer must treat each one as possibly missing.

| Field | Meaning |
|---|---|
| `canOpen: bool` | `notif.open` works for it. |
| `subText?`, `category?`, `color?` (`#RRGGBB`) | The app's sub text, Android category and accent. |
| `avatar?` | Image id of the large icon, usually the sender's photo. |
| `picture?` | Image id of the big picture (BigPictureStyle). |
| `progress?: {value, max, indeterminate}` | A notification that reports progress. |
| `conversation?: {id, title?, group: bool}` | MessagingStyle only. `id` is the conversation shortcut, else its title, else the key. |
| `messages[]` adds `me: bool`, `avatar?`, `picture?` | `me` marks the phone owner's own lines (their `sender` is their name or `You`). Each sender's photo has one id shared by their lines; `picture` is an image a message carries. |
| `actions[]` adds `semantic?` | What the button does, from `Notification.Action.getSemanticAction()`: `reply`, `mark_read`, `mark_unread`, `delete`, `archive`, `mute`, `unmute`, `thumbs_up`, `thumbs_down`, `call`, `mark_conversation_as_priority`, `conversation_is_phishing`. |
| `replies?: string[]` | Up to 3 ready-made answers: the app's own reply choices, then Android's suggested replies. Sent with `notif.reply` like typed text. |

| t | From | Fields |
|---|---|---|
| `notif.open` | desktop, request | `key` -> `ok`. Opens it on the phone as a tap in the shade would: the app's own target, else its conversation shortcut, else the app. When Android won't let the phone open it from the background, the phone shows a "Tap to open" notification instead. One that clears when tapped is cleared, so `notif.removed` follows. `denied` while deep mode blocks the app. |
| `notif.image` | desktop, request | `key`, `imageId` -> `data` (base64 PNG or JPEG, under 64 KB: pictures at most 720 px on the long side, photos 128 px). `not_found` once the notification changed or is gone. |

Both requests answer `not_found` once the notification is gone from the shade or would no longer be forwarded (its app turned off, deep mode, Do Not Disturb hiding unless Show during Do Not Disturb applies). A picture that points at a file is read only from the posting app's own content provider.

An image id is `<postTime>.<part>` (`picture`, `avatar`, `m<index>.a`, `m<index>.p`), so a re-post names its pictures anew, except a sender's photo in `messages[]` on a newer phone: `s<hash>.a`, the same across re-posts while the sender and their photo stay the same, so a desktop's cache keeps it. Ids are opaque to the desktop. Ask for them while the notification is the one you were told about. Notification pictures are private: the desktop keeps them in memory only, never on disk, and shows them only while its Pictures from notifications switch is on (on by default).

The desktop also opens a notification on the computer itself, with no message: in the app's web or desktop app for a few well-known apps, on CalmOS's own Messages or Calls page for the phone's texts and dialer, or the first web link written in it.

### `otp`

| t | From | Fields |
|---|---|---|
| `otp` | phone | `code`, `appName`, `time` |

The desktop copies it to the clipboard and shows it. It clears the clipboard after 60 s if the clipboard still holds the code.

### `sms` (CalmOS's full build, Settings > Computers > Text messages)

CalmOS reads texts from Android's SMS store and sends them through `SmsManager` itself, with `READ_SMS`, `RECEIVE_SMS` and `SEND_SMS`. Only the `full` build declares `SEND_SMS`; the `play` build never lists `sms` or `mms` and answers `sms.*` and `mms.send` with `unsupported`. With the switch off or a permission missing, requests answer `denied`.

| t | From | Fields |
|---|---|---|
| `sms.threads` | desktop, request | `limit?` -> `threads: [{threadId, address, name?, snippet, time, unread}]` |
| `sms.messages` | desktop, request | `threadId`, `before?`, `limit?` -> `messages: [{id, threadId, address, body, time, out: bool}]` |
| `sms.send` | desktop, request | `address`, `body` |
| `sms.new` | phone | `message` (same shape as above). A desktop puts it into the thread list and that thread's open conversation as they are, and asks `sms.threads`/`sms.messages` again only when it cannot: a thread it does not list yet, or a message without `id` and `threadId` (a received text the phone could not find in its store in time is sent with `id: ""` and `threadId: 0`). |

#### Picture and group texts (`mms`, listed with `sms`)

The phone lists `mms` whenever it lists `sms` (a phone that lists `sms` without `mms` runs an older CalmOS). Reading needs nothing new on the wire: `sms.threads`, `sms.messages` and `sms.new` carry MMS too, with these fields added. A computer that does not know them still sees each MMS's words as `body`.

- Thread: `addresses?: string[]` and `names?: string[]` (contact names in the same order, `""` when unknown) list everyone in a group thread, with `group: true`. `address` stays the first of them. `snippet` for a thread whose newest message is an MMS is its words, else `Photo`, `Video`, `Audio`, `Contact`, `Attachment` or `Picture message`.
- Message: `id` starts `mms:`; `mms: true`; `parts?: [{partId, mime, name?}]` for its pictures and other attachments (never its words or layout); `recipients?: string[]` on a group MMS; `name?` (the sender's contact name); `waiting: true` with an empty `body` for one the phone's texting app has not downloaded yet. On a received MMS, `address` is the sender; on a sent one, the first recipient.

CalmOS is not the phone's texting app, so it never downloads an MMS itself: it reads what the texting app stored, and reports a received MMS as `sms.new` once that app has downloaded it. RCS chats are not in Android's message store and have no public API, so they never show; replying to an RCS notification still works through `notif.reply`.

| t | From | Fields |
|---|---|---|
| `sms.thumb` | desktop, request | `partId` -> `data` (JPEG base64, 400 px long side), `w`, `h` (the picture's own size). `not_found` for an attachment that is not a picture. |
| `sms.part` | desktop, request | `partId` -> `stream`, `name`, `size`, `mime`, then the attachment's bytes on `stream`, as the phone stored them |
| `mms.send` | desktop, request | `addresses: string[]` (one or more, at most 20), `body?`, `attachments?: [{stream, name, size, mime}]` -> `{}` once Android has the message to send. The desktop streams each attachment right after the request, as with `chats.send`. The phone shrinks pictures to JPEGs that fit the carrier's MMS limit (Android's carrier config, 300 KB when it does not say) and refuses anything else that does not fit. At most 10 attachments. A plain text to one person still goes as `sms.send`. |

Android stores a sent MMS itself because CalmOS is not the default texting app, the same as a sent SMS, so it shows up in `sms.messages` once the carrier takes it.

#### Read on one, read on both (`readSync`, listed with `sms`)

Newer phones list `readSync` with `sms`, and newer desktops always list it. With both, a conversation read on either side is read on the other. It goes with Settings > Computers > (that computer) > Text messages.

| t | From | Fields |
|---|---|---|
| `sms.read` | desktop, request | `threadId` -> `how`: `app` (the texting app's own Mark as read was pressed), `cleared` (its notification was cleared from the shade), or `none` (it had none for that thread). The desktop sends it when the person opens a conversation with unread texts, or texts from it, while its window is in front and the conversation's texts have loaded. One that failed is asked again when the conversation is opened or the window comes to the front again. |
| `sms.read` | phone, event | `threadIds: string[]`: threads that had unread texts in the phone's store and now have none (the texting app marked them read, or their unread texts were deleted). A count that only goes down is not sent, and a look at the store that fails, in part or whole, sends nothing. Sent only to desktops that list `readSync`. The desktop shows them read at once and asks `sms.threads` again. |

Android lets only the default texting app change a text's read flag, and CalmOS is not one, so the phone does not write it. It reads the conversation through the texting app's notification instead: the notification from the default texting app (or a usual one) whose title, MessagingStyle senders or people name the thread's numbers, sender ids or contact names, and that is a group exactly when the thread is. Numbers match whole, country code included; one written without a code takes the phone's own (from its SIM, network or locale). A group's notification must show everyone in the thread, as a sender or named in its title, and a title that lists people must list no one else; otherwise it is left alone. Its Mark as read button (Android's `SEMANTIC_ACTION_MARK_AS_READ`, or a button worded so) reads it in that app too, and the store follows; with no such button the notification is cleared, and the texting app still counts the texts unread. Once the conversation has no notification left, the phone has nothing it may change: the desktop then keeps its own read mark for the thread, up to its newest text, until the phone says it is read or a newer text comes. To watch the other way, the phone observes the SMS and MMS stores while a desktop is connected.

After a desktop's `notif.reply`, the phone also presses that notification's Mark as read, where it has one and is still in the shade 1.5 s later with no newer message from someone else in it (its MessagingStyle messages; without those, only a notification left untouched), so a conversation answered on a computer is read on the phone.

### `calls`

| t | From | Fields |
|---|---|---|
| `call.state` | phone | `state: "ringing"\|"active"\|"idle"`, `number?`, `name?` |
| `call.answer` / `call.decline` | desktop, request | |
| `call.dial` | desktop, request | `number` |
| `contacts.search` | desktop, request | `q` -> `contacts: [{name, numbers: string[]}]` |

#### Call history (`calllog`, CalmOS's full build, Settings > Computers > Call history)

The phone lists `calllog` while Settings > Computers > Call history is on (off until turned on) and Android lets CalmOS read the call log (`READ_CALL_LOG`). Only the `full` build declares that permission; the `play` build never lists `calllog` and answers `calllog.list` with `unsupported`.

| t | From | Fields |
|---|---|---|
| `calllog.list` | desktop, request | `before?` (a `time`), `after?` (a `time`: only calls from then on), `limit?` (default 100, at most 500) -> `calls: [{callId, number, name?, type, time, duration, new?, hidden?, video?}]`, newest first |
| `calllog.changed` | phone | | The call log changed (a call ended, one was seen or deleted). The desktop asks again. |

On `calllog.changed` a desktop that has the list on screen asks with `after` set to the time of its 20th newest call and puts the answer in place of its calls from then on, which catches new calls and ones seen or deleted among the newest. When that answer is empty, fills `limit`, or matches what it has (so an older call changed), it asks for the whole list instead. A phone from before `after` ignores it and sends its whole list, which the desktop takes as is, once per `callId`.

`type` is `in`, `out`, `missed`, `rejected`, `blocked` or `voicemail` (a call answered on another device counts as `in`). `duration` is in ms. `new` marks a missed call nobody has looked at yet. `hidden` marks a private or unknown number, whose `number` is empty. `name` is the phone's cached contact name, else the launcher's own contact lookup. Calling back is `call.dial` and needs the `calls` feature.

### `clipboard`, `files`, `links`, `photos`

| t | From | Fields |
|---|---|---|
| `clip.set` | both | `text` |
| `file.offer` | both | `stream`, `name`, `size`, `mime`, `clip?` | Receiver saves to Downloads (phone: MediaStore Downloads/CalmOS; desktop: ~/Downloads). Sender starts streaming right away. With `clip: true` (see below) it goes on the clipboard instead. |
| `link.open` | both | `url` |
| `photos.recent` | desktop, request | `limit?`, `before?` (a `time`) -> `photos: [{id, name, time, added, width, height, size, kind?, duration?, mime?}]`, newest first |
| `photos.thumb` | desktop, request | `photoId` -> `data` (JPEG base64, 256 px long side) |
| `photos.get` | desktop, request | `photoId`, `offset?`, `length?` -> `stream`, `name`, `size`, `mime`, `offset?`, `length?`, then the stream |

Videos (`videos`): the phone puts videos in `photos.recent` only for a
computer whose hello lists `videos`, merged with the photos by `added`,
newest first. A video has an id starting `video:` (then its MediaStore id),
`kind: "video"`, `duration` in ms and its `mime`; photos have none of these.
The phone lists `videos` while it can read videos (Android 13+:
`READ_MEDIA_VIDEO`, or a partial pick of photos and videos; older: storage).
`photos.thumb` gives a video's poster frame. `photos.get` on a video may
carry `offset` and `length` to send only those bytes: the reply echoes them
and `size` stays the whole file's, so a computer can play a long video
straight off the phone in ranges. `offset` at or past the end fails. With
neither field, `photos.get` sends the whole file, as before.

Clipboard images (`clipimage`): a copied image travels as a `file.offer`
with `clip: true`, `mime: "image/png"`, PNG bytes at most 4096 px on the long
side and 40 MB. The receiver puts it on its clipboard so any app can paste
it (the phone also keeps it in clipboard history) and does not send it back.
Either side sends one only to a peer whose `hello.features` has
`clipimage`, so older apps never see the flag and never save a clipboard
image to Downloads. The same switches as `clip.set` apply.

JPEG clipboard images (`clipjpeg`, computer only): the phone keeps a copied
photo as the JPEG it is instead of turning it into a PNG many times the
size, and sends it as `mime: "image/jpeg"` (name `Clipboard.jpg`) only to a
computer whose hello lists `clipjpeg`; that computer turns it into PNG for
its clipboard. A computer without it still gets PNG bytes, as before. PNGs
and screenshots always go as PNG.

The phone sends new screenshots the same way, as a clipboard image only:
nothing new on the wire.

A computer lists `clipboard` in its hello only while its Share clipboard
switch is on, and says hello again when the switch changes. Without it the
phone sends no copy on its own; what the person sends on purpose (Send to
computer, the notification's Send clipboard, the assistant) still goes.

The phone does the same with its own Clipboard switch (Settings > Computers,
on by default, `companion.clipboard` in config.json): it lists `clipboard`
only while the switch is on, and sends a new hello when it changes. Without
it the computer sends no copy on its own, and the phone sends none either.
Sends on purpose still go both ways. Phones from before the switch always
list `clipboard`, so older computers see no change.

### `device`, `media`, `apps`

| t | From | Fields |
|---|---|---|
| `device.status` | phone (event and request reply) | `battery`, `charging`, `ringer: "normal"\|"vibrate"\|"silent"`, `dnd: bool`, `dndSync?: bool`, `dndShow?: bool` |
| `ringer.set` | desktop, request | `mode` |
| `dnd.set` | desktop, request | `on` |
| `device.volume` | desktop, request | `step?: -1\|1`, `level?` -> `level`, `min`, `max` | Phones that list `launcher`. The media volume one step down or up, or set to `level` (`level` wins when both come); neither just reads it. Kept to `min`..`max`, and shown on the phone with its own volume panel. `err unsupported` where the phone's volume is fixed. |
| `find.ring` | desktop, request | `on` | Loud on the alarm stream even on silent, until `on:false` or touched on the phone. |
| `media.state` | phone | `playing`, `title?`, `artist?`, `appName?`, `pkg?`, `position?`, `duration?`, `art?` (JPEG base64, 256 px) or `null` when nothing plays |
| `media.control` | desktop, request | `action: "play"\|"pause"\|"next"\|"prev"\|"volume_up"\|"volume_down"` |
| `apps.list` | desktop, request | -> `apps: [{pkg, label}]` |
| `app.open` | desktop, request | `pkg`, `shortcutId?` |
| `app.shortcuts` | desktop, request | `pkg` -> `shortcuts: [{id, label}]` |

What a computer does while the phone is on Do Not Disturb comes from two switches on the phone, Settings > Computers > Notifications, sent in `device.status` and sent again when either changes:

- `dndSync` (Sync Do Not Disturb, on by default): the computer goes on Do Not Disturb too. It shows no banners for anything from the phone, still lists it all, and may say it is quiet because of the phone. A phone without the field (older builds) means on, which is what computers always did.
- `dndShow` (Show during Do Not Disturb, off by default, only ever true while `dndSync` is false): the phone also sends what its DND hiding takes off the phone, and the computer shows banners for everything as usual.
- With both false, the computer is not quiet itself, but holds back banners for notifications marked `dndSilenced`; what DND lets through (a starred contact, an allowed app) still gets one.

The sync is one way: the computer's own pause never changes the phone. `dnd.set` still turns the phone's Do Not Disturb on and off.

### `calm`: deep mode, profiles, sync, screen time

| t | From | Fields |
|---|---|---|
| `deep.state` | phone (event and request reply) | `active`, `goal?`, `endsAt?` |
| `deep.start` | desktop, request | `goal?`, `minutes` (25, 50 or 90) |
| `deep.end` | desktop, request | |
| `profile.state` | phone | `id`, `name`, `profiles: [{id, name}]` |
| `profile.set` | desktop, request | `profileId` -> the new `profile.state` fields |
| `sync.list` | desktop, request | `kind: "tasks"\|"spends"\|"habits"\|"notes"`, `known?` (notes only, below) -> `items: object[]` |
| `sync.upsert` | desktop, request | `kind`, `item` -> `item`. An `item` without `id` creates one. |
| `sync.delete` | desktop, request | `kind`, `itemId`, `date?` (tasks only, `YYYY-MM-DD`) |
| `sync.changed` | phone | `kind` | The desktop calls `sync.list` again. |
| `screentime.days` | desktop, request | `days` (1 to 7) -> `days: [{date: "YYYY-MM-DD", apps: [{pkg, label, minutes}]}]` |

The phone is the only source of truth for tasks, spends, habits and notes; the desktop keeps a read cache for when the phone is away and does not edit offline. A kind the phone does not have replies `unsupported`. Item shapes:

- `tasks`: `{id, text, done, createdAt, completedAt, order, rolledFrom, rolledTo, time?, profile?, date}`. `date` is the day the task sits on (`YYYY-MM-DD`). Upsert reads `text`, `date?` (default today), `time?` (`HH:MM`) and `done?`.
- `habits`: the phone's habit definition (`id`, `name`, `startDate`, `enabled`, `order`, `daysOfWeek`, and the rest) plus `doneToday`, `canTapToday`, `doneDays`, `elapsedDays`. Upsert with `id` reads `doneToday?` and `name?`; `name` without `id` adds a habit, and past the phone's limit it replies `busy`.
- `spends`: `{id, amount, currency, category, merchant, remark, day: "YYYY-MM-DD", time}`, the last 30 days. Upsert adds one from `amount`, `note?`, `category?` (default `Other`); editing and `sync.delete` reply `unsupported`.
- `notes`: `{id, text, updated, rev?}`. `id` is the file name. `rev` is the note's version (when it changed and its size); a newer phone leaves it out for a note whose folder doesn't say, or that changed in the last few seconds. A desktop may send `known: {id: rev}` for the notes it already holds with their words; the phone then sends a note whose `rev` matches without `text`, and every other note whole. The list is still complete, so a note missing from it is gone. A phone that ignores `known` sends every note whole, which the desktop takes as a full replacement; a desktop that can't fill in a missing `text` asks again without `known`.

Deep mode on the desktop: while `deep.state.active`, the desktop holds back mirrored notifications and blocks the apps and sites the person chose on the desktop.

### `assistant`, `chats`

| t | From | Fields |
|---|---|---|
| `assistant.ask` | desktop, request | `text` or `choice` -> streams `assistant.delta`, then the final `ok` with `text`, `failed: bool`, `choices?: [{id, label, detail}]`, `sources?: string[]` |
| `assistant.delta` | phone | `re`, `text` (appended), `bubble?: true` (chats only: this text starts a new persona bubble) |
| `chats.list` | desktop, request | -> `chats: [{id, title, updated}]`, `bot` (the chat bot's name, for "Message Ponshi") |
| `chats.get` | desktop, request | `chatId` -> `chatId`, `title`, `messages: [ChatMessage]` (below) |
| `chats.send` | desktop, request | `chatId?` (new chat if absent), `text` (may be empty with attachments), `attachments?: [{stream, name, size, mime}]` -> streams `assistant.delta` and `chats.step` with `re` = this request id, final `ok` with `chatId`, `title`, `text`, `messages: [ChatMessage]` (this turn, from the user's message on) |
| `chats.step` | phone | `re`, `stepId`, `kind: "thought"\|"tool"`, `label`, `detail?`, `state: "active"\|"done"\|"failed"`. Sent again with the same `stepId` when it changes. |
| `chats.thumb` | desktop, request | `attachmentId` -> `data` (JPEG base64, 400 px long side) |
| `chats.file` | desktop, request | `attachmentId` -> `stream`, `size`, `mime`, then the file's bytes on `stream` |

A `ChatMessage` is one row as the phone's chat shows it:

- `{role: "user", text, time, attachments?: [{id, kind: "image"|"file", name, mime, size, w?, h?}]}`
- `{role: "assistant", text, time, sources?: string[]}`, one per persona bubble, so an answer the bot sent as two texts is two rows
- `{role: "step", kind, label, detail?, state, time}`, the thinking and tool steps before an answer, in the words of the phone's step rows. Offers to remember something are not steps.

Text is Markdown, as the phone renders it. Text that follows a step starts a new row, so the desktop places live text and steps in the order they arrive.

`chats.send` attachments: the desktop picks odd stream ids, sends the request, then streams each file right after it like any other stream (`stream.end` with the SHA-256). The phone takes those streams while handling the request, waits for all of them, then imports each the way its own picker does: photos are downscaled to JPEG, files must be PDF, Markdown, CSV, JSON or text, at most 10 per message and 20 MB each. A refused or broken file fails the request with a readable `msg` such as "Can't attach notes.zip. Photos, PDFs and text files work." The model gets the bytes only inside the request; the saved chat keeps a reference, exactly as on the phone.

Errors carry the words the phone's chat would show (for example "Couldn't read an attached photo or file"), at most 180 characters.

The phone keeps one assistant conversation per computer while it is connected, the same one the phone's own assistant runs, with the same bot (name and voice) as the phone's chat. When a reply carries `choices`, the next `assistant.ask` with `choice: <id>` picks one (its `text` is ignored). Anything that needs the person's approval on the phone answers in the reply text instead of acting.

The assistant runs on the phone with the phone's tools and login. The desktop never holds the person's AI credentials.

### `screen` (the phone's screen; control is `control` below)

| t | From | Fields |
|---|---|---|
| `screen.start` | desktop, request | `maxSize?` (long side px, default 1280) | The phone asks for screen capture consent on the phone itself; from Android 14 it asks for the entire screen, not one app (some phones may still offer one app). Reply `ok` with `stream`, `width`, `height`, `codec: "avc"` once capture runs, or `err denied`. Newer phones add `control: true` when this computer may also control the phone through this share: every share comes with control while control is on for this computer (see `control` below), and is view only otherwise. Newer phones on Android 8+ add `touch: true`: they take `control.touch` (below). |
| `screen.stop` | both | | |
| `screen.resume` | desktop, request | `stream` | Phones that list `screenResume`, from computers that list it. Takes back a share held after its connection dropped: see below. Reply `ok` with the same fields as the `screen.start` reply and a new `stream`, or `err not_found`. |
| `screen.key` | desktop, request | | Newer phones, whose `screen.start` reply has `keyFrames: true`. The desktop lost its picture (its decoder fell behind or failed) and asks for a key frame to start again from. Reply `ok`; the key frame follows on the stream. The phone honours at most one every 250 ms. Without `keyFrames` the desktop waits for the next key frame, at most 2 s away. |
| `screen.state` | phone, event | `shown`, `reason?` | Newer phones. Whether the share can show the phone's screen right now: see below. |
| `screen.set` | desktop, request | `maxSize?`, `bitrate?`, `awake?`, `lowLatency?`, `interactive?`, `stats?`, `paused?`, `frameRate60?`, `threadBoost?`, `thermal?` | Newer phones. Changes the share this computer runs: see below. Reply `ok` with `width` and `height`, the frame size the stream switches to, `awake` when `awake` was sent, `lowLatency` when `lowLatency` was sent (phones with the encoder test mode), `interactive` when `interactive` was sent (phones that list `interactiveVideo`), `stats` when `stats` was sent (phones that send `screen.stats`), `paused` when `paused` was sent (phones that pause the picture), and each test switch that was sent (phones that list `mirrorTests`). `err denied` when this computer runs no share. |
| `screen.audio.set` | desktop, request | `on` | Phones that list `mirror.audio`. Turns the phone's sound on or off for the share this computer runs: see below. Reply `ok` with the same fields as `screen.audio`. `err denied` when this computer runs no share. |
| `screen.audio` | phone, event | `on`, `reason?`, `stream?`, `codec?`, `rate?`, `channels?` | Phones that list `mirror.audio`. Whether the phone's sound plays on this computer now, sent on every change: see below. |
| `screen.stats` | phone, event | `bitrate`, `frames`, `dropped`, `ms`, `unacked` | Newer phones, every 2 s while the desktop asked for them with `screen.set` `stats: true`, until `stats: false` or the share ends: the screen encoder's bit rate now (bits per second, what adaptive bit rate runs it at), frames out of the encoder and frames held back or cut short for a slow link in the `ms` since the last one, and video bytes sent and waiting for this computer's ack now. A phone that sends them echoes `stats` in the `screen.set` reply; older phones leave it out and send none. Older desktops never ask. The desktop shows them in its delay readout's details (shown "—" without them). |
| `screen.statusBar` | phone, event | `h24?`, `zone?`, `offset?`, `battery?`, `charging?`, `ringer?`, `dnd?`, `wifi?`, `wifiLevel?`, `cell?`, `cellType?`, `data?`, `noSim?`, `airplane?`, `bluetooth?`, `btConnected?`, `vpn?`, `alarm?`, `apps?`, `icons?` | Phones that list `mirror.statusBar`, to a computer that lists it too, while that computer's share runs: what the phone's own status bar shows, sent once the share starts (and again after `screen.resume`) and then on every change, at most once a second. See the status bar below. |

Stream size and quality (newer phones). `screen.start` also takes `rotate?` and `bitrate?` (bits per second). The computer asks for what is sharp in its window and no more. `maxSize` is the frame's long side in pixels, which the phone keeps to 320..1920 and to its own screen, keeping the screen's shape with even sides. `bitrate` is kept to 500 000..12 000 000; without it the phone picks one from the size as before (4 bits per pixel, 1 to 8 Mbit/s). With `rotate: true` in `screen.start` the frame turns with the phone: when the screen turns, the stream switches to a frame of the turned screen. Without it a turned phone shows letterboxed in the frame it started with, as before. On a switch (a turn, or `screen.set` with another size or bit rate) the phone starts a new encoder on the same stream: new parameter sets and a key frame come first, then frames of the new size; the desktop reads the size from the decoded frames. `control.gesture` points are always 0..1 of the frame being shown. While a computer controls the phone, the phone keeps its screen on from the moment control starts (an invisible 1x1 window of the control service that takes no touches holds the screen on) and lets it sleep again when control stops or the connection drops. `awake: false` lets it sleep during control, `awake: true` holds it on again; it does nothing without control, and the reply's `awake` says whether the screen is held on now. The desktop sends `screen.set` again, debounced, when its window is resized, moves to a display with another pixel density, or turns, and only when the size changes by 15% or more. Older phones answer `screen.set` with `err unsupported` and ignore `rotate` and `bitrate`; the desktop then keeps the stream it has. Older desktops send none of these and get the stream as before.

Pausing the picture (newer phones). While the desktop's mirror window is out of sight (minimized, hidden, or its page hidden, as when the system reports it fully covered) for 0.6 s, the desktop sends `screen.set` with `paused: true`; as soon as it shows again, `paused: false`. It never pauses while it records the window's picture. A phone that pauses echoes `paused` in the reply, lets go of its screen encoder and detaches the virtual display's surface, so nothing is captured, encoded or sent; the stream stays open, and the phone's sound (`mirror.audio`, its own capture), control and `screen.state` go on as before. On `paused: false` it starts a new encoder at the size and bit rate asked meanwhile, so new parameter sets and a key frame come first, as on any switch. Older phones leave `paused` out of the reply and keep sending; the desktop then does not ask again during that share. Older desktops never send it. The live camera and the virtual camera use the camera's own stream and are not affected.

What the share can show (newer phones). Some of the time the share shows black where the phone's screen is, and the phone can tell why: it sends `screen.state` with `shown: false` and a `reason`, then `shown: true` once the screen shows again. It sends nothing while the screen shows from the start, and each change once, after the `screen.start` reply. Reasons: `off`, the phone's screen is off (or showing its always-on display); `app_lock`, the phone's own app lock screen is on top, which keeps out of screen captures; `one_app`, the person shared one app (Android 14+, where the phone asks for the entire screen but some phones may still offer one app) and that app is not on the screen, told once it stays so for 600 ms. The desktop shows a short note over the screen and keeps the phone's buttons. A desktop that meets a reason it does not know says only that the screen can't be shown. Android does not tell the sharing app about other windows that keep out of captures (apps that block screen sharing, and from Android 15 windows with passwords or other sensitive content while the screen is shared); those show black with no `screen.state`. Older desktops ignore `screen.state`.

Reconnecting (`screenResume`, newer phones and desktops). Both list `screenResume` in their hello; it goes with Settings > Computers > (that computer) > Phone screen. When the connection carrying a running share closes without either side ending the share (a Wi-Fi blip, a new address), a phone whose computer listed `screenResume` holds the share for 25 s instead of stopping it: it keeps Android's screen capture (so no new consent is asked), but detaches the encoder at once and releases it, so nothing is captured or sent; it ends control and the phone's sound for that share, lets the screen sleep, and its notification says it is reconnecting to that computer, with Stop sharing. Only that same computer may take the share back: its new connection must complete the Noise handshake with the same paired key, and ask for the stream the share had. It does so with `screen.resume` once the phone's `hello` on the new connection lists `screenResume`. The phone then starts a new encoder for the screen as it is now and replies as to `screen.start`, with a new `stream`; parameter sets and a key frame come first, then frames, and `screen.state` is told again if the screen can't be shown. A share whose picture was paused (`paused` above) comes back sending; a desktop whose window is still out of sight asks for the pause again. Test switches (`mirrorTests`) carry over to the taken-back share, and the reply says which run, as the `screen.start` reply does. Control comes back only if the share had control when it dropped and control is still allowed for that computer now, decided as for a new share: the reply's `control` says so, and `control.state` with `on: false` follows when it had control and does not now. The phone's sound waits for `screen.audio.set` again. The phone stops the held share as before when 25 s pass, when another paired computer connects, when the person stops it, when the computer sends `screen.stop` or `screen.start` on its new connection, when Computers is turned off, or when that computer is unpaired or may no longer see the phone's screen at the drop. A `screen.resume` for anything else (no held share, another computer, another stream, too late) gets `err not_found`. If the computer comes back before the phone noticed the old connection drop, the phone holds the share at that moment, moves it to the new connection and closes the old one. Desktops: while a share runs they watch the link closely (2 s pings, dead after 6 s of silence, see `ping` above), dial again at once when it drops, show "Reconnecting…" over the last picture with no input taken, and say the share ended if it is not back within 24 s. Older phones never list `screenResume` and stop the share when the connection closes, as before; older desktops never list it, so a newer phone stops their share as before.

Drag and drop on the screen window (computer only, nothing new on the wire). Files dropped on the window that shows the phone's screen go to that phone with `file.offer`, one after another, exactly as Send files sends them, and only while the phone lists `files` (it leaves it out when Send files and links is off for this computer); folders are not sent. A screenshot drags out of the window as a PNG made from the frame on screen, which needs nothing from the phone, but only from the small handle beside Options; the screen itself never drags out or gets selected, view only or with control, as it is the phone's screen and not a picture.

Status bar on the screen window. Where the top of the upright picture comes through blank (dark and plain, with no clock or icons, as when the phone hides its status bar or leaves it black in the capture), the desktop draws its own over it, clear of the drawn camera. It is not part of the picture, so screenshots and recordings leave it out, and it goes as soon as the strip shows a real bar again. Its colour comes from the picture: a few times a second, only when a new frame came in, the desktop reads a small copy of the top of the frame (about 16% of its short side, at most 240 px wide), finds the first rows that differ from the blank strip, and takes the usual colour of a thin band just below them, the app's own top bar. The drawn bar takes that colour, with dark text and icons when its luminance is past about 0.5 and light ones under it (with some room either side, so a colour near the turn does not flip), and eases into a new colour. When the band is not one colour (a picture), it gets the band's colour darkened, with a soft scrim and light icons. Where the strip ends sets the bar's height, between 5% and 11.5% of the short side; past that, the app's top counts as the strip's colour.

What the bar shows comes from the phone where it can (`mirror.statusBar`, newer phones and desktops; both list it in their hello, and it goes with Settings > Computers > (that computer) > Phone screen). While a share runs, a phone sends `screen.statusBar` to the computer that runs it, if that computer listed `mirror.statusBar`: the whole state each time, once when the share starts or is taken back, then on every change, at most once a second (signal levels are read every 3 s, the rest on Android's own broadcasts and callbacks). Each field is left out when the phone can't read it with what it holds: `h24` (the phone shows a 24-hour clock), `zone` (its time zone id) and `offset` (minutes from UTC now), so the desktop shows the phone's time in its format, ticking it itself; `battery`, `charging`, `ringer` and `dnd` as in `device.status`, only to a computer allowed Battery, ringer, volume and Find my phone; `wifi` (on Wi-Fi) and `wifiLevel` (0..4); `cell` (mobile signal 0..4, Android 9+), `cellType` (5G, LTE or 4G as the carrier names it, LTE+, H+, H, 3G, E, G, 1X; only while mobile data is in use and only with Phone permission granted, and 5G over LTE only from Android 12), `data` (mobile data carries the phone's internet), `noSim`, `airplane`; `bluetooth` (on) and `btConnected` (a headset or speaker connected; from Android 12 only with Nearby devices granted); `vpn`; `alarm` (an alarm is set); `apps`, the packages whose notifications the status bar shows, newest first, one per app, at most 5, only what this computer may see as notifications (notifications on for computers and for this computer, the same rules as `notif.posted`, no silent ones); and `icons`, each app's small notification icon as a 48 px PNG (base64), white with its own alpha, sent once per app per share. The desktop keeps icons from earlier messages and draws them in the bar's ink. Hotspot and location in use are not sent: Android gives apps no public way to read them. On the bar, left of the camera: the clock (with no AM or PM) and the apps' small icons, with a dot for more than fit; right of it, left to right: the alarm, Bluetooth, VPN, Do not disturb, vibrate or silent, Wi-Fi, the mobile signal with the network's name while mobile data is in use (airplane mode in its place, a crossed signal with no SIM), then the battery percent and icon, with a bolt while charging. With an older phone, the desktop shows what it has: its own clock in its own format, the full-colour icons of apps from `notif.posted`, Do not disturb, the ringer and the battery from `device.status`, and Wi-Fi while the link runs over the same Wi-Fi. Older desktops never list `mirror.statusBar` and get no `screen.statusBar`.

Video stream chunks: H.264 Annex-B access units, each chunk prefixed with an 8-byte header: 1 byte flags (bit 0 = key frame, bit 1 = codec config), 7 bytes big-endian presentation time in microseconds. An access unit larger than one chunk continues in the next chunks with flags bit 7 set. Every chunk of an access unit except the last is full (60 000 bytes including the header), so the desktop knows an access unit is complete when a chunk is shorter or the next one has bit 7 clear. The desktop decodes with WebCodecs `VideoDecoder`. The encoder adds a key frame of its own every 2 s; with a computer that lists `liveAck` (which also asks for key frames with `screen.key` when it needs one) only every 10 s, as a safety net. Newer desktops rewrite a Baseline SPS whose VUI leaves out `max_num_reorder_frames` (most Android encoders do) to say 0 before decoding, as WebRTC does: hardware decoders otherwise hold back several frames in case they need reordering. An SPS that gives a value above 0 is left as it is. This changes nothing on the wire.

Falling behind. With a computer that does not list `liveAck`, when it falls 4 MB behind, the phone drops frames until the next key frame and asks its encoder for one, as before. With `liveAck`, the phone lets at most about 0.4 s of video, at the bit rate its encoder runs at now (below the asked one while adaptive bit rate holds it down), wait for an ack, and at least 64 KB (two ack steps: what waits is only known to within one, so at 500 kbit/s that is about 1 s). While the last key frame may still be on its way (the time it takes at that rate, plus 0.4 s), there is room for it on top, and for as much again or the 0.4 s, whichever is less (at least 64 KB). Past that it drops frames until what waits is back under a quarter of that (at least 48 KB), then asks its encoder for one key frame and sends from there. Parameter sets always go. Adaptive bit rate (newer phones, with a computer that lists both `liveAck` and `adaptiveBitrate`): the bit rate from `screen.start` / `screen.set` (or the phone's own pick) becomes a ceiling, and the phone runs the screen encoder at or below it, changed in place with no restart and no message, so the desktop's decoder sees nothing but smaller or larger frames. Every 0.5 s the phone takes the least video that waited for an ack before any frame in that time; key frames and the 32 KB ack step only make short peaks, which that leaves out. A dropped frame, or a queue that stays above about 150 ms of video (at least 48 KB), steps the rate down at once, to 60% after a drop and 75% for a queue, then at most once every 1.5 s. When the queue stays under about 80 ms of video (at least 32 KB) while the stream uses at least 40% of its rate, for 2 s in a row and 4 s after the last step down, it steps up 15%, back to the ceiling at most. A still screen says nothing about the link and changes nothing. It never goes under an eighth of the ceiling or 500 kbit/s (or the ceiling, if that is lower). A new size or ceiling keeps the same share of the ceiling. The frame size and frame rate stay as asked. Without both features the encoder runs at the asked bit rate, as before. Interactive targets (phones that list `interactiveVideo`): while this computer controls the phone and the pointer is on the mirror's screen and was moved, pressed, scrolled or typed with in the last 3 s, the desktop sends `screen.set` with `interactive: true`, and `interactive: false` once idle, when the pointer leaves the screen or the window loses focus, or when control ends. Only on a change, and never to a phone without the feature. While it is on, the phone lets about 225 ms of video wait instead of 0.4 s before dropping frames, and adaptive bit rate aims for a queue under about 50 ms instead of 80 ms and steps down above about 100 ms instead of 150 ms; the byte floors above stay, so at low rates nothing changes. Nothing else is sent: no extra traffic keeps Wi-Fi awake. A new share starts with it off. `screen.start` may also carry `startBitrate` (bits per second, under `bitrate`): newer phones with adaptive bit rate on start the encoder there instead of at the ceiling, kept to the floor above, and climb back toward the ceiling as above. The desktop sends it only when the session runs over Tailscale through a relay (the peer in `tailscale status --json` has no `CurAddr`, names a `Relay` or `PeerRelay`, and is not marked inactive): the lower of 60% of the ceiling and 2 Mbit/s, so the first key frames do not queue behind a DERP server. Older phones ignore it and start at the ceiling; a direct Tailscale path, the same Wi-Fi and the cable start at the ceiling as before. When the desktop's decoder falls more than 6 frames behind, or fails, it skips to the next key frame and, where the phone offers `keyFrames`, asks for one with `screen.key` or `camera.key` (at most once a second while it waits).

On Android 10+ the screen encoder runs at real-time priority with low latency where Android has it, takes at most 60 frames a second, makes no B-frames (Baseline profile, and said outright on Android 10+), and uses the H.264 level that fits the frame; an encoder that refuses these settings gets the ones from before. A new bit rate alone (`screen.set` with `bitrate`, same size) is applied to the running encoder with no restart. While a share or the live camera runs, the phone holds a Wi-Fi lock (low latency on Android 10+, high performance otherwise) so Wi-Fi power saving doesn't add delay; it lets go when the stream ends.

The phone's sound (`mirror.audio`). Phones on Android 10+ list `mirror.audio`; it goes with Settings > Computers > (that computer) > Phone screen, like `screen`. The sound is off until the computer that runs the share sends `screen.audio.set` with `on: true` (newer desktops do once the share is live, unless the person turned Phone sound off in the window). The phone then captures what apps play (Android's playback capture, on the same screen capture consent, for media, game and unknown uses), so apps that opt out of capture and calls stay silent, and the phone's own speaker keeps playing. Every change goes out as `screen.audio`: `on: true` with `stream`, `codec: "aac"`, `rate` (48000) and `channels` (2), sent before the stream's first chunk; or `on: false` with `reason`: `permission`, the phone has no audio permission yet (Android asks for it for any playback capture; the phone shows a note that asks for it, and the sound starts by itself once it is allowed); `failed`, the capture or the encoder could not start or stopped; `unsupported`. `on: false` with no reason is the sound turned off. `screen.audio.set` with `on: false` ends the stream with `stream.end`; the end of the share ends it too, with no `screen.audio`.

Sound stream chunks: AAC-LC at about 128 kbit/s, one AAC frame (1024 samples) per chunk, with the same 8-byte header as video: 1 byte flags (bit 1 = codec config), 7 bytes big-endian presentation time in microseconds, on the same clock as the video's. The first chunk is the AudioSpecificConfig with bit 1 set; a desktop that misses it builds one from `rate` and `channels`. The desktop acks the sound stream every 4 KB; the phone drops sound frames (never the config) while more than 24 KB wait for an ack, so sound is lost rather than heard late. The desktop plays frames as they come behind a small buffer of about 80 ms and drops what would play more than about 250 ms late. Older desktops never send `screen.audio.set` and get no sound; older phones don't list `mirror.audio`, so newer desktops don't ask.

Low-latency encoder (test, newer phones). Off unless the desktop asks: its window menu has "Low-latency encoder (test)", saved with the window's other choices. With it on, `screen.start` carries `lowLatency: true`. The phone then picks a hardware H.264 encoder over a software one where it has one (Android 10+ says which are hardware; before that, software encoders are known by name), and on top of the settings above asks for Android 11's low-latency mode where that encoder lists it (`FEATURE_LowLatency`; Android documents it for decoders, so few encoders do), an operating rate of 60 frames a second where the encoder handles that at the frame size, and intra refresh where the encoder has it (`FEATURE_IntraRefresh`): the picture is refreshed a slice at a time over 30 frames, and key frames come every 10 s (instead of every 2 s for a computer that does not list `liveAck`), or whenever asked (`screen.key`, or catching up). Without intra refresh the key frame interval stays as above. No vendor-only keys. An encoder that refuses any of it gets the usual settings, and so on down as above. Phones with the test mode add `lowLatency` to the `screen.start` reply: `true` when it runs, `false` when it is off or the encoder refused it; the desktop says which when it asked. Turning it on or off during a share sends `screen.set` with `lowLatency` only to a phone whose reply had the field; the phone restarts its encoder at the same size (new parameter sets and a key frame first, as on any switch) and the reply echoes what was asked. Older phones leave the field out and ignore `lowLatency`; older desktops never send it.

Test switches (phones that list `mirrorTests`). Like the low-latency encoder test, each is off unless the desktop asks, has its own item in the window menu (shown only for such a phone), and is saved with the window's other choices: `screen.start` carries each one that is on as `true`, and switching one during a share sends `screen.set` with just that field. The `screen.start` reply carries all three and the `screen.set` reply each one sent, saying what runs. `frameRate60`: the encoder is told the frame rate it really gets (60, or the thermal cap) instead of 30, only with the tuned settings; the encoder restarts at the same size, as for `lowLatency`. `threadBoost`: the phone's connection write and read threads run at display priority while the share runs, and go back to their priority from before when it is switched off or the share ends. `thermal` (Android 10+, `false` in the reply before that): the phone watches its thermal status; at moderate it runs the share at 60% of the bit rate asked for, at severe at 40%, with the long side at most 960 and at most 30 frames a second (a new encoder), never under 500 kbit/s; it goes back as the phone cools, or when switched off. The frame size the reply gives is the one after these caps. Older phones leave these fields out of their replies and ignore them; older desktops never send them.

### `control` (tap and type on the phone through the mirror)

The phone lists `control` only while Settings > Computers > Control from computers is on (after its disclosure was accepted) and Android runs its accessibility service, `PhoneControlService`, and Settings > Computers > (that computer) > Control the phone is on (it is on unless turned off there). That service listens to no accessibility events and cannot read the screen; it only replays input. A computer may control the phone only through a `screen` share it started, which the person allowed on the phone in Android's screen capture consent; control ends with that share. The phone does not ask per share whether to allow control: while all of the above hold when the share starts, it comes with control, and otherwise it is view only. While it can, the share's notification on the phone names that computer ("macmini is controlling this phone") and has Stop control and Stop sharing; it is ongoing and comes back if swiped away. Stop control ends control and sends `control.state` with `on: false`, and the share goes on view only; Stop sharing ends the share. Newer phones draw nothing over the phone's screen; older ones show a pill on top of every app that does what Stop control does. A phone whose notifications are off (for CalmOS or its screen sharing channel) shares view only. Anything else is `err denied`. While the phone is locked, or while a share of one app (Android 14+) has that app off the screen, `control.*` answers `err failed`.

| t | From | Fields |
|---|---|---|
| `control.gesture` | desktop, request | `path`: flat `[x, y, t, x, y, t, ...]`, x and y 0..1 of the mirrored frame, t ms since the press; `wait?`. One point or no movement is a press of the last `t` (a long press when long enough; newer phones play a press under 350 ms as a 40 ms tap); movement is a swipe or drag, and a still hold of 350 ms or more before moving stays a hold, then a drag (one finger, Android 8+). A press that starts on the frame's black bars (the phone turned since the share began) is `err failed`. With `wait: true` newer phones answer once the gesture has played or was cut off (at most 12 s), so the desktop can hold its next wheel swipe until then instead of cutting this one off; older phones ignore `wait` and answer at once. The desktop sends no wheel swipe shorter than 3.5% of the frame (it would be a tap); a gentle scroll gathers until it is that long, and what is left is dropped once the wheel rests for 0.4 s. |
| `control.touch` | desktop, request then events | `phase`: `down`, `move`, `up` or `cancel`; `path`: flat `[x, y, t, ...]` as in `control.gesture`, t ms since the press. Only to a phone whose `screen.start` reply has `touch: true`. One touch sent as it happens, so the phone answers a press, a drag or a long press while the button is still down instead of replaying the whole touch once it comes up. The press (`down`, one point) is a request with an `id`, answered `ok` once the finger is down, or refused as `control.gesture` is. A press may carry `time: true` (a desktop showing its delay readout); newer phones then add `ptsUs` to the `ok`: when the finger went down, in microseconds on the clock of the screen stream's presentation times, so the first frame with a time at or after it is the first captured after the touch. The phone adds it only while the stream's times are on its own monotonic clock (each encoded frame's time is a little before now), and never unasked. Older phones ignore `time` and answer a plain `ok`; the desktop then times only the round trip. Each `move` carries the points the pointer passed since the last part (none: the finger is still down, sent about once a second while it rests), and `up` the point where the button came up, if new; both are events with no `id` and no answer. `cancel` lifts the finger where it is. The phone plays the parts in the order they came, on its connection's reader thread: one finger held down between parts (Android's continued strokes), each part played over the time it took on the computer within 48 ms, and faster (never under half that) while earlier parts are still playing, so it never falls behind. A part with no finger down is dropped. The phone lifts a finger it has heard nothing about for 3 s, and when control or the share ends. If Android cuts the touch off (a finger on the phone itself), the next part puts a new finger down where the pointer is. A press while text or a key the desktop sent before is still unanswered waits for that answer, so a tap never overtakes what was typed before it. Desktops send `control.gesture` instead to phones without `touch`. Newer desktops send the wheel and touchpad scrolling to a `touch` phone as `control.touch` too: one finger that follows the wheel as it comes, put down only once the wheel has moved far enough not to be a tap, kept 8% in from the screen's edges (where it would leave them it lifts at the edge, still moving, and goes down again with room ahead), and lifted once the wheel stops, moving at the wheel's last speed when that is fast, so the phone's own fling carries on. A touchpad's momentum arrives as more wheel events and is followed like the rest. Older desktops, and any desktop with an older phone, send the wheel as `control.gesture` swipes. Nothing new is asked of the phone. |
| `control.pinch` | desktop, request then events | `phase`: `down`, `move`, `up` or `cancel`; `path`: flat `[ax, ay, bx, by, t, ...]`, both fingers at once, each 0..1 of the mirrored frame, t ms since the press. Only to a phone that lists `pinch` (below). Two fingers sent as they move, exactly as `control.touch` sends one: the press (`down`, one point for both fingers) is a request with an `id`, answered `ok` once both are down, or refused as `control.touch` is (`err unsupported` before Android 8); `move` (no points: still down, sent about once a second while they rest) and `up` are events. The phone plays each part as one gesture that continues both strokes, so the app sees both fingers move together, timed as `control.touch` times one finger; it lifts the fingers after 3 s without a part, when control or the share ends, and when a `control.touch` or `control.gesture` takes their place (a pinch likewise takes the place of a held touch). A part with no pinch down is dropped. If Android cuts the pinch off, the next move puts both fingers down again where the desktop has them. |
| `control.text` | desktop, request | `text` (up to 4000 chars) typed into the focused field. Android 13+; older phones answer `err unsupported`. |
| `control.key` | desktop, request | `key`: `backspace`, `delete`, `enter`, `tab`, `left`, `right`, `up`, `down`, `home`, `end`, `select_all`, `copy`, `cut`. Android 13+. |
| `control.input` | desktop, request | `ops`: what the computer's keyboard typed since the last one, in order (at most 200 parts and 20 000 characters of text; the desktop sends at most 150 and 16 000). Only to a phone that lists `typing`. A text part `{text, replace?}` is committed at the cursor as finished text (the computer's input method has already composed it: another script, an accent, an emoji), after deleting `replace` UTF-16 units before the cursor (at most 64: an accent held down on a Mac replaces the letter typed before it). A key part `{key, shift?, by?, count?}` is pressed `count` times (1..100, a held key), with Shift held around the presses when `shift` (selecting). `key` is any `control.key` name or `undo`, `redo`, `page_up`, `page_down`; `by` is `word` (left, right, backspace and delete move or delete a word: Ctrl with the key), `line` (backspace and delete delete to the line's start or end: Shift+Home or Shift+End, then the key) or `doc` (home and end go to the text's start or end: Ctrl with the key). Keys go to the focused field as key events with those modifiers, as from a hardware keyboard, so the app's own text handling moves, selects, deletes, undoes (Ctrl+Z) and redoes (Ctrl+Shift+Z); `select_all`, `copy` and `cut` use the field's menu actions. Parts play in order on the phone; if no field takes text, before or partway, the answer is `err failed`. An unknown key or `by` is `err unsupported`. Android 13+. |
| `control.nav` | desktop, request | `action`: `back`, `home`, `recents`, `notifications`, `quick_settings`, `lock` (Android 9+), `volume_up`, `volume_down`. No power menu. Newer desktops send `notifications` and `quick_settings` only to a phone without `launcher`; with it, the bell and the grid open the home screen's pages instead (`launcher` below). |
| `control.state` | phone, event | `on: false` when control is off for the share running now: right after the `screen.start` reply when control was turned off on the phone between its consent and the start of the share, or when the person stopped control on the phone. |

Typing (newer phones list `typing` along with `control`, on Android 13+; it goes with Control the phone). The desktop's mirror keeps a hidden text field focused while it controls the phone, so the computer's input method works as in any text box: what it composes (another script, a dead key and its letter, an accent held down, a picked emoji) goes as text once the composition ends, and the composition still open shows as a hint near the bottom of the screen; keys the input method takes are not sent. The desktop gathers what is typed for a frame, and while a message is on its way, and sends it as one `control.input`; a held key's repeats go as one part with a count. Shortcuts: Command on a Mac, Ctrl elsewhere, with A, C, X select all, copy and cut on the phone, V types the computer's clipboard text, Z undoes, Shift+Z (and Ctrl+Y) redoes; Option (Mac) or Ctrl with the arrows and Backspace or Delete moves or deletes a word; Command with the left and right arrows goes to the line's start and end and with the up and down arrows to the text's start and end, and Command+Backspace deletes to the line's start; Ctrl+Home and Ctrl+End go to the text's ends; Shift with any of these selects. Escape is back. The window's own shortcuts (save a screenshot, close, and the like) stay the window's. To a phone without `typing` the desktop sends `control.text` and `control.key` one at a time as before, leaving out what those phones can't do (Shift selection goes as a plain move; word, line and text moves, undo and redo are not sent).

`control.stop` (desktop, request, newer phones) ends control for the share this computer runs, as Stop control in the phone's notification (or the pill on older phones) does: the phone sends `control.state` with `on: false` and the share goes on view only. Reply `ok`, also when there was no control to end. Older phones answer `err unsupported`; the desktop then stops sending input and asks the person to tap the pill on the phone. On the older phones that have it, the pill stays while a computer controls it and shows in the mirrored picture too: Android has no public way to leave one window out of a screen capture (a secure window is blacked out, not left out). Newer phones have no pill, so nothing of CalmOS's shows in the picture.

`pinch`: newer phones on Android 8+ list it next to `control` (it comes and goes with `control`, and with that computer's Control the phone switch) and take `control.pinch`. Newer desktops turn a trackpad pinch on the mirror (Chromium sends it as wheel events with ctrl held, deltaY = -100 ln(scale)) into a pinch on the phone: two fingers centred on the pointer along the screen's diagonal, starting 30% of the diagonal apart to zoom in or 80% to zoom out, kept 20% to 92% apart and 4% in from each side (sliding inward as a pair near an edge), lifted 250 ms after the last wheel event. With a mouse, Alt (Option on a Mac) and drag pinches the way phone emulators do: one finger at the pointer and the other mirrored across the screen's centre, never closer than 8% of the diagonal. Two dots show the fingers. Ctrl and the wheel never zoom the mirror window's own page; with a phone that does not list `pinch` they do nothing on the phone and the window says once that pinching needs a newer version of the app on the phone. There is no two-finger rotate: Chromium gives a web page no rotation from a trackpad. Two-finger scrolling stays a swipe (`control.gesture`).

### `launcher` (the home screen's own pages, from the buttons under the mirror)

Newer phones list `launcher`. The computer can then open the launcher's own pages on the phone, the same as pressing their button on the phone's dock: the page shows on the phone's screen, and so in the mirror. It goes with Settings > Computers > (that computer) > Open apps, like `app.open`: a computer with it off gets no `launcher` in `hello.features` and `err denied`. It needs no control and no screen share, so a view-only share can use it too; nothing is tapped or typed for the person.

| t | From | Fields |
|---|---|---|
| `launcher.caps` | desktop, request | -> `screens: string[]`, `dndAccess: bool`. The pages that open now, in this order: `notifications`, `apps`, `search`, `tasks`, `settings`. A profile that leaves Notifications or Tasks off its dock leaves them out. `dndAccess` is false until the person allows CalmOS Do Not Disturb access in Android; `dnd.set` answers `err denied` until then. |
| `launcher.open` | desktop, request | `screen`: one of the pages above, or `dnd_access`. |

What each page is on the phone:

- `notifications`, `tasks`, `settings`: home's own Notifications, Tasks and Settings pages, the ones the dock switches between. Not Android's notification shade or quick settings.
- `apps`: the app list, with the keyboard down so every app shows.
- `search`: the same list with the keyboard up, ready to type.
- `dnd_access`: Android's Do Not Disturb access page, so the person can allow `dnd.set` on the phone.

The phone brings the launcher to the front on that page (search and chat on top close first, as the Home key does). A page the active profile hides answers `err failed` with a line that says so; a page this phone doesn't know answers `err unsupported`. While the phone is locked, `launcher.open` answers `err failed` ("Unlock the phone to open it"), so a page never waits unseen behind the lock screen.

The desktop's mirror (newer desktops). Under the phone, a phone that lists `launcher` gets back, home and recents (with control only, as before), then Notifications (`launcher.open` `notifications`), All apps (`apps`) and More. More opens a small menu above the buttons with Search, Tasks and Settings, Do Not Disturb (`dnd.set`, from `device.status`; while `dndAccess` is false it says so and offers `dnd_access`), the profile (`profile.set`, when the phone has more than one) and the media volume (`device.volume`). Each part shows only while the phone lists what it needs (`device` for Do Not Disturb and the volume, `profiles` for the profile). In a view-only share the buttons that need control are left out and the rest stay. The window's options menu has the same under Phone. A phone without `launcher` keeps the old five buttons with control only, the bell and the grid sending `control.nav` `notifications` and `quick_settings`; older desktops never send `launcher.*`.

### `camera` (photos, scans and the live camera)

Every use is confirmed on the phone: the camera app or document scanner opens there, or the phone asks before the live camera starts. The phone lists `camera` only while Settings > Computers > Camera is on (it is on by default) and the phone has any camera. While it is off, every `camera.*` request gets `err denied`. Turning it off withdraws a request the phone is still asking about (`err denied`), stops the live camera (`camera.stop` with a `reason`), and sends a new `hello` without `camera`.

| t | From | Fields |
|---|---|---|
| `camera.capture` | desktop, request | `mode: "photo" \| "document"`. The phone opens its camera app, or the document scanner (edge detection and cropping, up to 20 pages). Reply `ok` with `stream`, `name`, `size`, `mime`, `mode`, and `pages` for a scan, then the file streams under `stream`. One page comes as `image/jpeg`, more as `application/pdf`. Photos are turned upright. `err denied` when the person cancels on the phone, `err busy` while another camera request waits, `err unsupported` when the phone can't (a scan needs Google Play services). The phone waits up to 5 minutes. |
| `camera.start` | desktop, request | `facing?` (`back` default, `front`), `maxSize?` (long side px, default 1280, 320 to 1920). After the person taps Start on the phone: reply `ok` with `stream`, `width`, `height`, `codec: "avc"` and the camera state below. Frames use the `screen` video format. |
| `camera.set` | desktop, request | `facing?`, `torch?`, while the live camera runs. Reply `ok` with the camera state. |
| `camera.key` | desktop, request | Newer phones, whose `camera.start` reply has `keyFrames: true`: as `screen.key`, for the live camera. Reply `ok`. |
| `camera.state` | phone, event | The camera state: `rotation` (clockwise degrees that turn the picture upright, 0/90/180/270, follows how the phone is held), `facing`, `torch`, `hasTorch`, `canSwitch`. Frames are not rotated on the phone; the desktop turns them, and mirrors the front camera in its own preview only. |
| `camera.stop` | both | `reason?` from the phone. From the desktop it stops the live camera, or withdraws a `camera.start` the phone is still asking about; a photo or scan it waits for is left alone. |

The phone remote (`remote`) and nearby detection (`proximity`) are in [companion-protocol-remote.md](companion-protocol-remote.md).

### `phonefiles` (CalmOS's full build, Settings > Computers > Phone files)

A file manager for the phone's shared storage. Separate from `files`, which is only drop-to-send and needs no permission. The phone lists `phonefiles` only while Settings > Computers > Phone files is on and Android lets CalmOS manage all files: All files access (`MANAGE_EXTERNAL_STORAGE`) on Android 11 and newer, the storage permissions on 10 and older. Only the `full` build declares these; the `play` build never lists `phonefiles` and answers `files.*` with `unsupported`.

Paths are absolute phone paths. The phone resolves each one to its canonical form and refuses (`denied`) anything outside a shared storage root (`/storage/emulated/0`, SD cards), so `..`, symlinks out and `/data` all fail. Names in `name` are one segment: no `/`, `.`, `..`, NUL or more than 255 bytes. Hidden files are listed; the desktop hides names that start with a dot.

`entry` is `{name, path, dir, size, modified, mime?}` (`modified` in ms, `size` 0 for folders).

| t | From | Fields |
|---|---|---|
| `files.roots` | desktop, request | -> `roots: [{path, name, free, total}]`, internal storage first |
| `files.list` | desktop, request | `path` -> `path` (canonical), `entries: [entry]` |
| `files.stat` | desktop, request | `path` -> `entry` |
| `files.get` | desktop, request | `path` -> `stream`, `name`, `size`, `mime`, then the stream. `failed` for a folder. |
| `files.put` | desktop, request | `path` (folder), `name`, `size`, `stream` -> `entry`. The desktop sends the request, then streams right away. The phone writes to a free name (`name (1).ext`) and replies after `stream.end` once the SHA-256 matches; on a mismatch or `stream.cancel` it deletes the partial file and replies `failed`. A refusal is `err` plus `stream.cancel`. |
| `files.mkdir` | desktop, request | `path` (folder), `name` -> `entry`. `busy` if the name is taken. |
| `files.rename` | desktop, request | `path`, `name` (new name, same folder) -> `entry`. `busy` if the name is taken. |
| `files.delete` | desktop, request | `paths: string[]` -> `deleted`. Folders go with everything in them. Every path is checked before anything is deleted; roots are refused. |

Errors: `denied` (Phone files off, access not granted, or a path outside shared storage), `not_found`, `busy`, `failed`, `unsupported` (the `play` build).

Play: see [Google Play and the two builds](#google-play-and-the-two-builds) below.

## Google Play and the two builds

CalmOS has two builds with the same package id. `full` (what GitHub releases ship) holds everything above itself: reading and sending texts and picture texts, call history and phone files, each behind its own switch in Settings > Computers. `play` leaves out sending texts and MMS, call history and phone files, so its manifest never declares `SEND_SMS`, `RECEIVE_MMS`, `READ_CALL_LOG`, `MANAGE_EXTERNAL_STORAGE` or `WRITE_EXTERNAL_STORAGE`. It never lists `sms`, `mms`, `calllog` or `phonefiles`, hides their switches and their rows on a computer's access page, and answers their requests with `unsupported`. `READ_SMS` and `RECEIVE_SMS` stay in both builds for the money log and sign-in codes (`otp`).

Why `play` exists: publishing `full` on Play would need the SMS and Call Log Permissions Declaration, whose cross-device sync exception requires that syncing be the app's core purpose, which a launcher is unlikely to pass. It would also need the All files access declaration, which Play approves for apps whose core purpose is file management, so that is unlikely too.

## Feature group names for `hello.features`

`notifications`, `otp`, `sms`, `calls`, `clipboard`, `clipimage`, `clipjpeg`, `files`, `links`, `photos`, `videos`, `phonefiles`, `device`, `media`, `apps`, `launcher`, `deep`, `profiles`, `sync`, `screentime`, `assistant`, `chats`, `screen`, `screenResume`, `mirror.audio`, `mirrorTests` (phone: the screen share's test switches; goes with `screen`), `interactiveVideo` (phone: it takes `interactive` in `screen.set`; goes with `screen`), `mirror.statusBar` (both: the phone sends `screen.statusBar` during a share; goes with `screen`), `readSync` (both: `sms.read` both ways; goes with `sms`), `camera`, `control`, `typing`, `pinch`.

`screenResume` is listed by both sides (a share survives a short drop; see reconnecting above). Computer only: `liveAck` (it acks live video every 32 KB; see streams above), `adaptiveBitrate` (the phone may run the screen share below the bit rate it asked for while the link falls behind; see falling behind above).
