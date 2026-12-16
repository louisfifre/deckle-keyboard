# Changelog

All notable changes to Deckle Keyboard are recorded here.

The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and the project
adheres to [Semantic Versioning](https://semver.org/). This file is generated from the commit
history by `scripts/changelog.ps1`; do not edit it by hand.

## [0.16.3](https://github.com/louisfifre/deckle-keyboard/compare/dictation-v0.16.2...dictation-v0.16.3) - 2026-12-16

### Fixed

- Stop announcing the dictated text to TalkBack

## [0.16.2](https://github.com/louisfifre/deckle-keyboard/compare/dictation-v0.16.1...dictation-v0.16.2) - 2026-12-16

## [0.16.1](https://github.com/louisfifre/deckle-keyboard/compare/dictation-v0.16.0...dictation-v0.16.1) - 2026-12-16

### Added

- Keyboard accessibility: live last words, state, key actions, 48 dp keys, lasting clipboard offer
- App accessibility: live text, button state, Clear always shown, centred Start, errors as snackbars, settings help lines

## [0.16.0](https://github.com/louisfifre/deckle-keyboard/compare/dictation-v0.15.2...dictation-v0.16.0) - 2026-12-16

### Added

- Read a received event log with the person's age identity
- Keep the event log in a rotating file, seal it with age and compare release versions
- Reach the event log and the version check from Kotlin
- Send every observation through one event hub kept on file
- Log the life cycle and what the app touches in the system
- Send the sealed event log through the share sheet
- Update from the latest GitHub release through Android's installer

### Fixed

- Let the settings sheet scroll, and send the log from its last row

## [0.15.2](https://github.com/louisfifre/deckle-keyboard/compare/dictation-v0.15.1...dictation-v0.15.2) - 2026-12-16

## [0.15.1](https://github.com/louisfifre/deckle-keyboard/compare/dictation-v0.15.0...dictation-v0.15.1) - 2026-12-15

## [0.15.0](https://github.com/louisfifre/deckle-keyboard/compare/dictation-v0.14.2...dictation-v0.15.0) - 2026-12-15

### Added

- Cut utterances on a constant silence and a set paragraph pause
- Offer the cut silence and the paragraph pause as two rows of the settings

### Fixed

- Make the suspension silence longer than the longest paragraph pause

## [0.14.2](https://github.com/louisfifre/deckle-keyboard/compare/dictation-v0.14.1...dictation-v0.14.2) - 2026-12-14

## [0.14.1](https://github.com/louisfifre/deckle-keyboard/compare/dictation-v0.14.0...dictation-v0.14.1) - 2026-12-14

### Fixed

- Let the notification that the text is copied leave by itself

## [0.14.0](https://github.com/louisfifre/deckle-keyboard/compare/dictation-v0.13.0...dictation-v0.14.0) - 2026-12-14

### Added

- Add an undo key, move the cursor by words after letters, and give Enter the shape of the other keys

### Fixed

- Bring the voice line back to its width as soon as it is at its widest
- Show no waiting line while the speech model loads

## [0.13.0](https://github.com/louisfifre/deckle-keyboard/compare/dictation-v0.12.2...dictation-v0.13.0) - 2026-12-14

### Added

- Put the clipboard and three keys in the keyboard bar, and the last words on their own line
- Lay the keyboard's keys beside the text, keep the copied texts, and offer a copy for ten seconds
- Open the keyboard's panel from a clipboard button, with the copied texts in two columns and one column of round keys
- Give the keyboard one height and two tabs, square keys, and the characters a command line asks for

### Fixed

- Keep the voice line narrow at rest and widen it no further than the text
- Ask Android for dark buttons under the keyboard in the light theme

## [0.12.2](https://github.com/louisfifre/deckle-keyboard/compare/dictation-v0.12.1...dictation-v0.12.2) - 2026-12-13

### Fixed

- Keep the keyboard bar above the buttons Android draws in the keyboard's window

## [0.12.1](https://github.com/louisfifre/deckle-keyboard/compare/dictation-v0.12.0...dictation-v0.12.1) - 2026-12-13

### Fixed

- Keep the end of a dictation an ongoing notification on the dictation's channel

## [0.12.0](https://github.com/louisfifre/deckle-keyboard/compare/dictation-v0.11.3...dictation-v0.12.0) - 2026-12-13

### Added

- Widen the voice line while a sentence closes, and show the next words as a waiting line that the text fades into

## [0.11.3](https://github.com/louisfifre/deckle-keyboard/compare/dictation-v0.11.2...dictation-v0.11.3) - 2026-12-13

### Fixed

- Tell the end of a dictation on a silent channel

## [0.11.2](https://github.com/louisfifre/deckle-keyboard/compare/dictation-v0.11.1...dictation-v0.11.2) - 2026-12-13

## [0.11.1](https://github.com/louisfifre/deckle-keyboard/compare/dictation-v0.11.0...dictation-v0.11.1) - 2026-12-13

## [0.11.0](https://github.com/louisfifre/deckle-keyboard/compare/dictation-v0.10.1...dictation-v0.11.0) - 2026-12-13

### Added

- Name the app Deckle Keyboard

## [0.10.1](https://github.com/louisfifre/deckle-keyboard/compare/dictation-v0.10.0...dictation-v0.10.1) - 2026-12-12

### Fixed

- Fill the frame's edge from the bottom while a sentence closes, instead of following the voice

## [0.10.0](https://github.com/louisfifre/deckle-keyboard/compare/dictation-v0.9.0...dictation-v0.10.0) - 2026-12-12

### Added

- Let the silence that ends a sentence be chosen, and tell when words wait for their text
- Mark the frame's edge while words wait for their text, and choose the silence that ends a sentence

## [0.9.0](https://github.com/louisfifre/deckle-keyboard/compare/dictation-v0.8.0...dictation-v0.9.0) - 2026-12-12

### Added

- Suspend a dictation, add the keyboard bar, and tell the end in one notification

## [0.8.0](https://github.com/louisfifre/deckle-keyboard/compare/dictation-v0.7.1...dictation-v0.8.0) - 2026-12-11

### Added

- Rewrite the encoder so that its normalizations hold in FP16
- Use a chip only when it agrees with the processor
- Ask for the AI chip again
- Load on the AI chip an encoder compiled ahead
- Add the recipe that makes the encoder compiled ahead

### Fixed

- Keep a chip's mark until it passes its check

## [0.7.1](https://github.com/louisfifre/deckle-keyboard/compare/dictation-v0.7.0...dictation-v0.7.1) - 2026-12-09

### Fixed

- Give each toolbar control an equal share and the level line more room

## [0.7.0](https://github.com/louisfifre/deckle-keyboard/compare/dictation-v0.6.0...dictation-v0.7.0) - 2026-12-09

### Added

- Keep the sound of every dictation when the user asks for it

### Fixed

- Stop asking for the AI chip, which gives no text

## [0.6.0](https://github.com/louisfifre/deckle-keyboard/compare/dictation-v0.5.0...dictation-v0.6.0) - 2026-12-09

### Added

- Draw the voice level as a wave across the frame and show when the text is being made
- Place the voice level above the measured background
- Try the graphics chip when the AI chip refuses
- End an utterance when Silero hears no more voice
- Take a window for voice from Silero's own threshold, as Deckle does

### Fixed

- Start a paragraph only after two seconds without a voice
- Declare libcdsprpc so the AI chip's runtime can load
- Stop trying the AI chip once its compiler ended the app
- Keep the wave clear of the frame and the loading indicator at the end of its row

## [0.5.0](https://github.com/louisfifre/deckle-keyboard/compare/dictation-v0.4.0...dictation-v0.5.0) - 2026-12-07

### Added

- Clear the frame of whole texts at a start and give the voice level
- Copy the text at each stop and clear the frame at each start
- One screen with a floating toolbar, a voice level and a settings sheet
- Show a word under each control of a docked toolbar

## [0.4.0](https://github.com/louisfifre/deckle-keyboard/compare/dictation-v0.3.0...dictation-v0.4.0) - 2026-12-05

### Added

- Leave on the screen only the text frame, its copy button and the microphone

## [0.3.0](https://github.com/louisfifre/deckle-keyboard/compare/dictation-v0.2.1...dictation-v0.3.0) - 2026-12-04

### Added

- Start a new paragraph after an utterance that ended on a pause
- Tell whether a voice was heard since the recording started
- Say at the end what is ready, what came back and what is missing
- Say when no voice is heard and when the microphone is taken
- Say under the download bar how fast the model comes, or why it waits

### Fixed

- Let the tile start a dictation over a PIN lock screen

## [0.2.1](https://github.com/louisfifre/deckle-keyboard/compare/dictation-v0.2.0...dictation-v0.2.1) - 2026-12-04

### Fixed

- Mark a whole text with a line of its own, so that an utterance without text never ends a dictation's transcription
- Read the screen reliably and give the emulator 4 GB
- Open the quick settings before touching the tile, and wait for the recording

## [0.2.0](https://github.com/louisfifre/deckle-keyboard/releases/tag/dictation-v0.2.0) - 2026-12-04

### Added

- Record with the screen locked and never lose a take
- Add the Rust core of a take, tested on Windows
- Redo the screen in Compose Material 3 with dynamic colours
- Record the raw microphone sound when the device declares it
- Record at the microphone's own rate, and show one button and the text panel
- Put a large round microphone button at the bottom, under a text frame that stands out by its surface role
- Cut the voice into utterances by its level above the background, and bring it to 16 kHz
- Run Parakeet Ultra through ONNX Runtime, its encoder on the Qualcomm AI chip in FP16 when it answers, else on the processor
- Make each dictation's text utterance by utterance into a journal beside its sound, and resume it after a crash
- Hand the model, the transcription and the dictations' text to Kotlin through JNI
- Transcribe while recording and after, in the service, and take up at start what was not transcribed
- Show the text as it comes, copy it to give it back, and fetch the model from the screen
- Show the newest words in the dictation's notification, unfolded and silent, and say when the text is ready
- Start and stop a dictation from a quick settings tile, locked screen included

### Fixed

- Let the text card grow and scroll the space under the button, as Material 3 asks
- Sync a dictation's header to the disk before its sound, so that its rate survives a phone that dies at once
- Fetch the model's small files before its encoder, and keep the newest words of the text in view
