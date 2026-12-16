# Changes in this fork

This build (github.com/zkiller1236/termux-kotlin-app, a fork of guaje/termux-kotlin-app) behaves differently from
the original Termux app in the ways below. Each section says what changed, how to use it, and what was measured on
the handset (Galaxy S24, Android 16). Terms in **bold** are defined in [GLOSSARY.md](https://github.com/zkiller1236/termux-kotlin-app/blob/main/GLOSSARY.md).

In Termux, run `termux-fork-changes` to read this guide (`termux-fork-changes --path` prints where it is installed).

| Version | Change |
|---|---|
| 2.5.3 | Soft-keyboard Enter, Tab and Backspace work under the kitty keyboard protocol |
| 2.5.4 | Extra-keys row: a gear key opens the side menu; Shift replaces `/` and `-` |
| 2.5.5 | No Agent Daemon notification; the daemon runs only while Termux sessions do |
| 2.6.0 | Sixel images |
| 2.7.0–2.7.2 | Kitty graphics protocol, including Unicode placeholders |
| 2.7.3 | Terminal output batched: kitty video about 25x faster |
| 2.7.4 | The screen no longer freezes after `exit` and reopening Termux |
| 2.7.5–2.7.6 | Full Termux:API built into the app (no separate Termux:API APK) |
| 2.7.7 | `termux-audio-output`: play PulseAudio on the speaker or Bluetooth |
| 2.7.8 | `termux-fork-changes` shows this guide inside Termux |

## Images in the terminal

### Sixel (2.6.0)

Programs that print sixel (`img2sixel`, `chafa -f sixel`, `timg -ps`) show images in the **cell grid**. Like xterm,
an image wider than the terminal is cropped, not shrunk: use `img2sixel -w <pixels>` or the program's size option.

### Kitty graphics protocol (2.7.0)

Programs that speak the kitty graphics protocol (`timg -pk`, `kitten icat`, `chafa -f kitty`, yazi, kb) work, with:

- direct, file and temporary-file transfer, chunking and zlib compression; RGB, RGBA and PNG;
- scaling, source rectangles, pixel offsets and stacked **placements** (newer on top);
- **Unicode placeholders**, which let images survive tmux (`set -g allow-passthrough on`; not yet tested on the
  handset);
- all delete commands.

Not supported: shared-memory transfer, animation frames (an animated image shows its first frame), z-index below
text. Images share a 192 MiB budget per screen; when it is full, images not on screen are dropped first.

### Faster output (2.7.3)

Termux redrew the whole view after every 4 KB of program output. It now processes output for up to 6 ms and redraws
once. Measured: a recorded `ffmpeg | timg -V -pk -` stream of 100 frames took 125.6 s before and 3.6 s after (0.8 →
27 fps); live 20 fps video plays in real time. Ctrl+C during a flood of output still returns the prompt in under 1 s.

## Termux:API built in (2.7.5, 2.7.6)

The original Termux needs the separate Termux:API app. Here the official Termux:API code (termux/termux-api,
GPLv3) is compiled into the main app, so every `termux-*` command from the `termux-api` package works without a
second APK. A permission (microphone, camera, location, SMS, contacts, call log, phone) is asked for the first time a
command needs it. `termux-notification-list` also needs notification access for Termux in Settings.

Differences from the separate app:

- API results go only to sockets owned by Termux itself.
- `termux-download -p ~/storage/downloads/...` works (links are resolved first).
- `termux-tts-engines` works on Android 16.
- `termux-infrared-*` reports no emitter instead of failing on phones without IR.
- Because the commands run in the Termux app, native programs can use the microphone too (PortAudio,
  OpenSL ES, AAudio) once the microphone permission is granted, for example Python `sounddevice`.

Measured on the handset: 25 commands, including `termux-microphone-record`, return correct output. Not yet run on
the handset: dialog, fingerprint, NFC, SAF, storage-get, location, speech-to-text, and the SMS, call log, contacts,
telephony and notification-list commands.

## Choosing the audio output: `termux-audio-output` (2.7.7)

Android plays media on the most recently connected headset. A USB microphone with a headphone jack counts as a
headset, so audio goes into the microphone instead of the speaker, and Termux's PulseAudio cannot choose another
device. `termux-audio-output` turns on the **audio relay**: PulseAudio sends its audio to the Termux app, which plays
it on the device you choose.

```sh
termux-audio-output speaker     # phone speaker, even with a headset connected
termux-audio-output bluetooth   # connected Bluetooth headphones (speaker when none)
termux-audio-output auto        # Android's normal routing (turns the relay off)
termux-audio-output             # show the current choice and where it is playing
```

- Covers programs that play through PulseAudio: `mpv` (`ao=pulse`), `paplay`, `ffplay` with PulseAudio, and so on.
  Programs that use OpenSL ES or AAudio directly, such as Python `sounddevice`, keep Android's routing.
- The choice is remembered. The command adds a marked block to `~/.config/pulse/default.pa` (an existing file is
  backed up once as `default.pa.bak-termux-audio-output`) and applies it to a running PulseAudio; `auto` removes it.
- Added delay is about 40 ms; mpv compensates for it.
- The relay releases the output device after 1 s of silence.

Measured on the handset with a Razer Seiren V2 X (USB microphone) and Sony WH-1000XM4 connected: `speaker`,
`bluetooth` and `auto` each played a test tone on the expected device, confirmed by Android's routing and by ear.

## Smaller changes

- **Extra keys (2.5.4):** the default row has a gear key that opens the side menu, and Shift instead of `/` and `-`.
- **Soft keyboard (2.5.3):** Enter, Tab and Backspace from the on-screen keyboard work when a program has enabled the
  kitty keyboard protocol.
- **Agent Daemon (2.5.5):** no permanent notification; the daemon runs only while Termux sessions do.
- **Reopen fix (2.7.4):** after `exit` and quickly reopening Termux, the old window no longer takes the sessions away
  from the new one (the symptom was a screen that never updated while typing still worked).
