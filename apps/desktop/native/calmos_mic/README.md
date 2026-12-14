# CalmOS Phone Mic (macOS)

Makes the phone's mic show up on a Mac as an input device named
**CalmOS Phone Mic**, which Zoom, FaceTime, QuickTime, Audio MIDI Setup and
any other app can pick. Linux needs nothing from here: CalmOS makes a
PipeWire/PulseAudio source with `pactl` (src/main/phonemic.ts).

| File | What it is |
| --- | --- |
| `blackhole/BlackHole.c` | The driver, [BlackHole](https://github.com/ExistentialAudio/BlackHole) v0.7.1 (commit 6008d295ff00c8b57412a23564619963f4ecbeac), unchanged. GPL-3.0, like this repo; its licence is in `blackhole/LICENSE`. |
| `Info.plist` | The driver bundle's plist, with CalmOS's bundle id and factory UUID. |
| `Makefile` | `make mac` builds `build/mac/CalmOSPhoneMic.driver` and `build/mac/calmos-mic-feed`, universal, ad hoc signed. |
| `calmos_mic_feed.c` | The helper CalmOS starts while the phone mic is on: phone PCM on stdin, played into the driver. |
| `install-mac.sh`, `uninstall-mac.sh` | Run as root by CalmOS from Settings > Phone as a mic, after macOS's administrator prompt. Nothing runs them otherwise. |

## How it fits together

BlackHole's source is built with CalmOS's names (see `DRIVER_MIC` in the
Makefile). It publishes two devices that share one ring buffer:

- **CalmOS Phone Mic**: input only, visible. Apps record from this.
- **CalmOS Phone Mic Feed**: output only, hidden (`CalmOSPhoneMic_2_UID`).
  Only `calmos-mic-feed` opens it, by UID.

When the phone mic turns on, the phone streams 48 kHz mono 16-bit PCM over the
link (`mic.start` in docs/companion-protocol.md). CalmOS pipes it into
`calmos-mic-feed`, which plays it into the hidden device; BlackHole hands the
same samples to whoever records from CalmOS Phone Mic. When nothing is being
fed, the input reads silence.

## Signing

`make mac` signs both with an ad hoc signature (`codesign --sign -`), the same
as building BlackHole from source. Macs with Apple silicon refuse to run
unsigned arm64 code at all, and an ad hoc signature is enough for that
([Apple's Universal Apps release notes](https://developer.apple.com/documentation/macos-release-notes/macos-big-sur-11_0_1-universal-apps-release-notes)).
The driver isn't opened by the person, so Gatekeeper doesn't check it: it is
loaded by coreaudiod from `/Library/Audio/Plug-Ins/HAL` after an administrator
puts it there. `install-mac.sh` clears the quarantine mark a download leaves on
it. The release build's own signing step (scripts/sign-mac.cjs) may re-sign it
with the CalmOS Release certificate, which works too. A Developer ID and
notarization are only needed to ship the driver in its own downloadable .pkg.

## Install by hand (development)

```sh
make mac
sudo sh install-mac.sh build/mac/CalmOSPhoneMic.driver
# and to take it out again
sudo sh uninstall-mac.sh
```

`killall coreaudiod` is how both scripts restart Core Audio; since macOS 14.4,
`launchctl kickstart` of coreaudiod is refused with SIP on, and the scripts
only try it as a fallback.

## Adding an output later

A "CalmOS Phone" output (Mac audio to the phone's earbuds) is a second bundle
from the same `blackhole/BlackHole.c`: copy the `DRIVER_MIC` block with its own
`kDriver_Name`, bundle id and a new factory UUID in a second plist, make device
1 a visible output-only "CalmOS Phone" and device 2 a hidden input-only tap,
and add a helper that records from the tap and writes PCM to stdout for CalmOS
to stream to the phone.
