# Deckle Keyboard

Deckle Keyboard turns your speech into text on your Android phone, and the phone does all the work. Start a dictation, lock the screen, put the phone in your pocket and talk for as long as you want. When you stop, the text is ready to copy. Pauses become sentences, and longer pauses become paragraphs. Nothing you say leaves the phone.

It is the mobile part of [Deckle](https://github.com/louisfifre/deckle), a local companion for Windows, and it keeps the way Deckle's dictation works.

## What it does

- **Dictation with the screen locked.** You can start it from the app, from a quick settings tile, or from its keyboard, once you have chosen it as a keyboard in Android's settings.
- **Nothing you said is lost.** The sound is kept until its text is complete and copied. If a call takes the microphone, recording resumes once it is back. If the phone stops the app, the sound recorded so far is kept and transcribed the next time the app opens.
- **Text as you speak.** Each sentence is transcribed while you keep talking, so the text is ready soon after you stop.
- **On the phone only.** The speech model runs on the phone: on the AI chip or the graphics chip of a Qualcomm phone when it can, otherwise on the processor. The app uses the internet only to download the model once.

## Install

You need a phone with Android 14 or later.

1. On the [releases page](https://github.com/louisfifre/deckle-keyboard/releases), download `deckle-keyboard-<version>.apk` from the latest release.
2. Open the file on the phone. Android asks whether the app you opened it from may install apps: allow it, then go back and tap **Install**.
3. Open Deckle Keyboard while on Wi-Fi and tap **Download speech model**. The model is about 1.3 GB. The download goes on when you close the app, and you can dictate before it ends: the sound is kept and transcribed once the model is there.

A newer release installs over the app you have and keeps your dictations.

## Languages

The speech model is NVIDIA's Parakeet TDT 0.6B v3, which knows 25 European languages, English and French among them, and finds the language by itself.

## License

Deckle Keyboard is free software under the GPL-3.0: see [`LICENSE`](LICENSE). The libraries and the model it uses come with their own licenses, listed in [`NOTICE.md`](NOTICE.md). Changes from one version to the next are in [`CHANGELOG.md`](CHANGELOG.md).
