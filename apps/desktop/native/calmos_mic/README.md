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

## CalmOS Phone (the phone as a headset)

`make mac` also builds a second bundle from the same `blackhole/BlackHole.c`
(the `DRIVER_OUT` block, `InfoPhone.plist`): `CalmOSPhone.driver`, with a
visible output-only "CalmOS Phone" and a hidden input-only "CalmOS Phone Tap"
on one ring buffer. `calmos-phone-tap` records the tap and writes 48 kHz
stereo s16le PCM to stdout for CalmOS to stream to the phone
(`src/main/headset.ts`). With `--switch CalmOSPhone_UID` it makes CalmOS Phone
the default and alert output while it runs, so the Mac's own speakers stay
quiet, and puts the old output back when it stops; `--restore` only puts it
back, which CalmOS runs at launch after a crash.

Reading the tap counts as recording to macOS, like any input device. An app
without Microphone access gets silence, not an error, so CalmOS carries
`NSMicrophoneUsageDescription` (electron-builder.yml) and asks for access
before the first start; the tap runs as CalmOS's child, so CalmOS's answer
covers it. Release builds are signed with the CalmOS certificate
(`scripts/sign-mac.cjs`), so the answer holds across updates; a local build
signed ad hoc may be asked again after each rebuild.

Install it the same way, alone or with the mic driver:

```sh
sudo sh install-mac.sh build/mac/CalmOSPhone.driver
sudo sh uninstall-mac.sh CalmOSPhone.driver
```
