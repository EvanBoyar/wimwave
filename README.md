# Wimwave

Sends sound to a nearby radio by drawing on a phone's screen. No radio hardware is involved, and the range is a few
centimetres.

## How it works

A panel writes one line at a time, and all of its column wires swing to each new line together. A picture made of plain
horizontal lines is therefore a waveform with one sample per line, at roughly 300,000 samples a second. It comes out at
the wanted frequency and at copies around every multiple of the line rate.

- **Beacon**: alternate light and dark lines carrying a long-short-short beep. Heard on every odd multiple of half the
  line rate, whatever that rate is.
- **Line rate**: starts from the display timing in Google's kernel source, 2450 lines x 120 Hz = 294,000 on a Pixel 11.
  It can be typed in, or measured.
- **Tuning**: every number on the dial can be picked, in steps of 10, 1 or 0.1 kHz. `Planner.nearest` sends on the closest
  frequency the screen can manage and the dial says where that is. The miss is at most 5 kHz for AM, 1.6 kHz for SSB,
  0.4 kHz for CW, 8.3 kHz for FM.
- **FM**: narrow, with 5 kHz of swing, in the AM broadcast band, 10 m and 6 m. Copies of the signal repeat every half line
  rate, about 147 kHz, which leaves no room for a full 200 kHz broadcast FM channel. The dark gap between frames
  adds a 120 Hz buzz, which a receiver with a narrow FM filter mostly removes.
- **Measuring** (`LineMeter`): a radio tuned to the beacon plays a pattern that sits in the top half of the picture, then
  the bottom half, then nowhere. The mic hears how much later the second one arrives in each frame. That gives the lines
  per frame as a ratio to the refresh period, so the radio's tone, the room and the mic's clock all cancel out.
- **On air**: stripes fill the screen, and the controls slide away after a few seconds. While they are up they cost about
  2 dB. They are full height, which takes the same bite out of every line and adds no buzz.

## Layout

- `dsp/` signal processing and frequency planning, no Android dependencies
- `audio/` microphone, file decoding, message playback
- `Rig.kt` settings and state. Every `Setting` knows its default and can be reset alone.
- `OnAirActivity.kt`, `LineRenderer.kt` the transmitter
- `ui/` the interface

## Build

Open in Android Studio, or run `./gradlew :app:assembleRelease` (JDK 17+, Android SDK 35).
`./gradlew :app:testDebugUnitTest` checks the signals against a simulated panel, radio and room, and renders every screen
to `app/build/shots`.

## Release

Push a tag such as `v1.4`, or publish a release on GitHub with a new tag of that form. The workflow in
`.github/workflows/release.yml` runs the tests, builds the app with the tag's version, and attaches `Wimwave-1.4.apk` to
the release. A tag like `v1.4-beta` makes a pre-release.

Android only installs an update signed with the same key as the app it replaces. Save the key as two repository secrets,
under Settings, Secrets and variables, Actions:

- `SIGNING_KEYSTORE`: a PKCS12 keystore holding a key named `wimwave`, encoded as base64
- `SIGNING_PASSWORD`: its password

Without them the release still builds, but with a one-time key, so each version has to be uninstalled before the next.

## Fonts

Barlow is used under the SIL Open Font License, in `FONT-LICENSE.txt`.
