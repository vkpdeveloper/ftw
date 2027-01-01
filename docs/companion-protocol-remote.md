# CalmOS companion protocol: phone remote and nearby

Two additions to [companion-protocol.md](companion-protocol.md), kept in their own file. Both sides implement them. Everything here rides the same Noise session and envelope; older peers ignore the new `t` values and never see a feature they do not list.

## `remote`: the phone controls the computer

The computer lists `remote` in its hello while its **Let phone control this computer** switch is on (Settings > Your phone, on by default; only the already paired, Noise-encrypted phone can use it). It says hello again when the switch changes. The phone sends these requests only to a computer whose hello lists `remote`.

| t | From | Fields |
|---|---|---|
| `remote.state` | phone, request | -> `actions: string[]` (what this computer can do right now), `volume?` (0-100), `muted?` |
| `remote.control` | phone, request | `action`, `level?` (0-100, `volume_set` only) -> `volume?`, `muted?` |

Actions:

- Media: `play_pause`, `next`, `prev`. The system's media keys, so whatever app holds them on the computer answers.
- Volume: `volume_up`, `volume_down`, `mute` (toggles), `volume_set` with `level`.
- `lock`: locks the computer's screen.
- Slides: `slide_next`, `slide_prev` (Page Down and Page Up, like a presentation clicker), `slides_start` (F5), `slides_end` (Esc). The keys go to the app in front.

`volume` and `muted` come back only where the computer can read them cheaply (macOS and Linux with PipeWire or PulseAudio). A computer lists only the actions it can do: `volume_set` is not on Windows, `slides_start` is not on macOS, and Linux needs `playerctl` or an MPRIS player, `wpctl` or `pactl`, `loginctl` or `xdg-screensaver`, and `xdotool` (X11) or `wtype` (Wayland) for slides.

The computer maps each action to a fixed command; nothing from the phone is ever put into a command line except the volume level, which is clamped to a whole number from 0 to 100 first.

Errors: `denied` when the switch is off, or on macOS while CalmOS is not allowed under Privacy & Security > Accessibility (needed to press keys; the computer shows the system's prompt once). `unsupported` for an action this computer cannot do, with what is missing in `msg`. `failed` when the command did not work.

## `proximity`: the computer senses the phone nearby

Off by default. The switch is on the phone: Settings > Computers > **Nearby** (`companion.nearby` in config.json). While it is on, Bluetooth is on and Android allowed it, the phone sends a small Bluetooth Low Energy beacon and lists `proximity` in its hello. A computer that can listen for beacons lists `proximity` in its own hello. Turning Nearby off stops the beacon at once and the phone says hello again without `proximity`.

| t | From | Fields |
|---|---|---|
| `proximity.key` | computer, request | -> `key` (32 bytes, base64), `epochMs` (60000), `now` (the phone's clock, unix ms), `service` (newer phones: `"ca1e"`, the service UUID their beacon lists) |
| `proximity.changed` | phone, event | none: the key changed, ask for it again |

The computer asks for the key whenever the phone's hello lists `proximity`, and forgets the key when a hello from the phone does not list it. It keeps the key encrypted with Electron `safeStorage`, next to the pairing, so it can recognise the phone while it is not connected. With the key it keeps how far the phone's clock is ahead of its own: `now` minus the middle of the time between asking and the answer (0 when a reply has no `now`), learned again on each connection.

### The beacon

A legacy, non-connectable BLE advertisement with no name and no TX power, at Android's low-power interval (about once a second). It carries one manufacturer-specific data field with company id `0xFFFF` (the id reserved for tests, owned by no one) and 12 bytes:

```
token = HMAC-SHA256(key, ASCII "calmos-near" || u64 big-endian floor(unixMs / epochMs))[0..12]
```

Newer phones also list one 16-bit service UUID, `0xCA1E` (`0000ca1e-0000-1000-8000-00805f9b34fb`), 4 more bytes (20 of the 31 a legacy advertisement holds), and say `service: "ca1e"` in `proximity.key`. It is the same for every CalmOS phone and is not registered with the Bluetooth SIG; it is there only so a computer can ask its Bluetooth stack for this beacon alone and is not woken for every other device around. Older computers ignore it and read the manufacturer data as before; a computer treats a phone whose key reply has no `service` as an older phone (below).

The token changes every minute and Android rotates the Bluetooth address on its own, so the beacon carries no fixed identifier of the phone: only a computer holding the key can tell whose phone it is. The service UUID does say that a CalmOS phone with Nearby on is around, though not which one.

The phone changes the token with an inexact alarm that Android allows while the phone is idle, restarting the advertisement with the new token. A minute is as short as that can go: Android 12 and later allow an app about 72 such alarms an hour, and the alarm may come up to about three quarters of a minute late.

The computer works out the phone's current period from its own clock plus the phone's clock offset, and accepts a token only for that period or one on each side (the earlier one for a late alarm, the later one for clock error). It also remembers the newest period it has heard from each phone and never accepts an older one again. So a recorded beacon stops working as soon as the phone's next token has been heard, and two periods (about two minutes) after it was first sent at the latest. Replaying it to keep **Lock when my phone walks away** from firing works only for that long.

What it cannot stop is a live relay: someone who picks up the beacon near the phone and rebroadcasts it near the computer as it is sent. Telling that apart needs a two-way exchange with the phone, which this one-way beacon does not have. The lock is off by default, only ever locks, and waits for the computer to be idle, so a relay can only delay a lock, never unlock anything.

The key is the phone's own, one for all its computers. The phone makes a new one when Nearby is turned on and when a computer is unpaired, then sends `proximity.changed` so connected computers ask for it again; an unpaired computer is left with a key that no longer matches.

Test vector: key = bytes `00 01 02 ... 1f`, period 2900000 -> token `cd0b4706aae58489955b1cd4`.

### What the computer does with it

- **Connect faster.** When the phone's beacon shows up while it is not connected, the computer skips its retry backoff and dials right away (at most once every 10 s). This needs no switch on the computer.
- **Lock when the phone walks away.** Off by default: Settings > Your phone > **Lock when my phone walks away**, with **After** (15 s, 30 s, 1 min or 2 min, 30 s by default) and **Distance** (Close by: stronger than -65 dBm; Same room: -80 dBm, the default; Anywhere in range: any reading).

The lock follows these rules, so one missed reading never locks:

- The phone counts as near on any reading at the chosen distance, and as away once no such reading has come for the whole **After** time.
- The lock is armed only after the phone has been seen near, and disarms when it fires. It fires once, then waits for the phone to come near again. A lock the person makes themselves, sleep, and the screen locking also disarm it.
- It locks only while the scanner has been running and healthy for the whole **After** time. A scanner that stopped, or Bluetooth that went off on the computer, never counts as the phone leaving.
- It waits until nobody has touched the keyboard or mouse for the **After** time too, so someone working at the computer without their phone is never locked out mid-sentence.
- A network connection is not taken as a sign that the phone is near: Wi-Fi and Tailscale reach far beyond the desk.
- While the phone is connected and its hello does not list `proximity` (Nearby off, or Bluetooth off on the phone), nothing locks.

### Where it works

- macOS: CoreBluetooth through a JavaScript for Automation helper (`osascript -l JavaScript`). macOS asks once to let CalmOS use Bluetooth. While every phone it holds a key for has said `service`, the scan asks CoreBluetooth for that service only; with an older phone among them it takes every advertisement, as before. Either way the helper passes on only company `0xFFFF` data with a 12-byte token, and at most the strongest reading of each token every 2 s.
- Windows: the `BluetoothLEAdvertisementWatcher` WinRT API from Windows PowerShell, passive scanning.
- Linux: BlueZ. `bluetoothctl` holds an LE discovery open while it listens and the computer reads devices with `busctl`, every 3 s or once per burst (below). BlueZ drops a device about 30 s after it was last heard, so Linux notices the phone leaving that much later.
- Elsewhere, or without those tools, the computer does not list `proximity` and Settings says Nearby is not available on this computer.

The scanner runs only while something needs it, and only as much as that needs:

- **Listening all the time**, every reading: while **Lock when my phone walks away** is on, and while the Mac is locked with Unlock with phone set up (docs/companion-protocol-unlock.md). Unlock with phone no longer keeps it running while the Mac is in use.
- **In bursts**, for **Connect faster** alone (a phone with a key is not connected): on macOS and Linux the computer listens 3 s out of every 12, one reading per phone per burst, so a phone that comes back is heard within about 12 s. With Bluetooth off on a Linux computer it looks every 30 s. Windows listens all the time then, as before.
- **Not at all** while every phone with a key is connected and neither of the above is on.

Nothing here needs a new native module.
