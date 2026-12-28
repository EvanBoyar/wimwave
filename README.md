# Wimwave

Sends sound to a nearby radio by drawing on a phone's screen. No radio hardware is involved, and the range is a few
centimetres.

## Install

**[Download Wimwave.apk](https://github.com/EvanBoyar/wimwave/releases/latest/download/Wimwave.apk)** on an Android phone, open
it, and allow the install if asked. The link always gets the newest [release](https://github.com/EvanBoyar/wimwave/releases/latest).

On any other phone, or to try it without installing anything, **[open the web version](https://evanboyar.github.io/wimwaveweb/)**. It sends
AM and narrow FM. Its code is in [wimwaveweb](https://github.com/EvanBoyar/wimwaveweb).

## How it works

![Stripes on the screen become voltage swings in the panel, and the outline of the swings is the sound the radio plays](docs/how-it-works.svg)

*Voltages are estimates. On most phone OLEDs, darker means a higher voltage.*

A screen draws one line at a time. Wires run from the top of the screen to the bottom, and each time a new line is drawn,
they all switch to the voltage for that line's brightness. Changing voltages give off radio waves, so a picture made of
plain stripes is also a radio signal.

Light and dark stripes make a steady wave that a radio can tune to. Making them stronger and weaker in time with a sound
puts that sound on the wave, which is how AM radio works.

The app can also send narrow FM, which keeps the stripes at full strength and varies their spacing with the sound instead.
There isn't room for the wide FM that broadcast stations use, so it needs a radio that can receive narrow FM.

A Pixel 11 draws about 296,000 lines a second, enough to draw a wave of up to 148 kHz. AM radio starts at about 530 kHz, but
each line switches abruptly, which creates weaker copies of the signal at higher frequencies. The app picks its stripes so
that one of those copies lands where the radio is tuned.

That takes an exact line rate, which varies between phones. The app can measure it by playing a test pattern through the
radio and listening with the phone's mic.

SSB, RTTY, pictures and WSPR on the ham bands need more than that. If the app is off by a single line per frame, AM and FM
still sound fine, but SSB turns rough and lands off frequency. **Fine-tune**, under Line rate in Settings, sets the count
by ear: tune an SSB radio to the whistle and step until it is one clean note.

A Pixel 11 never quite gets there, because its screen's clock is unsteady. It drifts by about 0.02%, which the app follows as
it sends, and it also jitters at random, which nothing can undo. The jitter smears a tone by roughly 1 kHz on 160 m, 75 Hz at
480 kHz and 6 Hz at 137 kHz, so SSB is only worth using on the 2200 m band. AM and FM hide it.

## Text and pictures

These, and WSPR, are in the app's Digital tab. Each has a row of usual spots: one tap sets the band, frequency and sideband
that hams normally use for it. The dial still goes anywhere from 100 kHz to 60 MHz.

- **Text** goes out as [RTTY](https://en.wikipedia.org/wiki/Radioteletype), 45.45 baud with 170 Hz shift. Play the radio's
  sound into a decoder such as [fldigi](http://www.w1hkj.com/). Mark is the lower tone, 2125 Hz, so some decoders need
  their reverse setting on.
- **Pictures** go out as Robot 36 [slow-scan television](https://en.wikipedia.org/wiki/Slow-scan_television) in 37 seconds.
  The free [Robot36](https://f-droid.org/packages/xdsopl.robot36/) app on another phone can decode them from the radio's
  speaker. They come out cleanest in USB or LSB. Over AM, the screen's pause between frames leaves a few specks.

## WSPR (experimental)

Set your callsign and grid square in Settings. The app sends them as a two-minute
[WSPR](https://en.wikipedia.org/wiki/WSPR_(amateur_radio_software)) message, which software can pick out of a signal far too
weak to hear. Play the radio's sound into WSJT-X, set to WSPR. On the AM band an ordinary AM radio will do. On the ham
bands it needs a receiver in USB, and a line rate that is exactly right, since WSPR only looks at a 200 Hz slice.

The message has to state a power, and the lowest it allows is 1 mW. The screen puts out far less than that.

## Range

A radio wave at 1 MHz is 300 m long, so a phone is far too small to launch one. Everything within about 50 m is the near
field, which falls off as the cube of distance: twice as far takes 18 dB more signal. What helps is a mode that needs less
of it. WSPR can be read tens of dB below the point where sound disappears.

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
`.github/workflows/release.yml` runs the tests, builds the app with the tag's version, and attaches it to the
release as `Wimwave.apk`. The name stays the same so that the install link does too. A tag like `v1.4-beta` makes a pre-release.

Android only installs an update signed with the same key as the app it replaces. Save the key as two repository secrets,
under Settings, Secrets and variables, Actions:

- `SIGNING_KEYSTORE`: a PKCS12 keystore holding a key named `wimwave`, encoded as base64
- `SIGNING_PASSWORD`: its password

Without them the release still builds, but with a one-time key, so each version has to be uninstalled before the next.

## Fonts

Barlow is used under the SIL Open Font License, in `FONT-LICENSE.txt`.
