# Speak as long as you want, screen locked, and get back the whole text

> Not reviewed. Draft, not confirmed.

## Need

### Context of use

1. The [user](../GLOSSARY.md#user) thinks aloud with their phone, sometimes for hours: walking, driving, doing something else. They put the phone in a pocket and the screen [locks](../GLOSSARY.md#lock). On the computer they dictate with Deckle, and expect [the same way of working](../../../deckle/specs/dictation/deckle-dictation.md) on the phone.

### User need

1. The [user](../GLOSSARY.md#user) needs to start speaking, lock the phone and keep speaking for as long as they want, in order to get back everything they said as text, without ever losing what they said.

### Intended outcome

1. They lock the screen and keep speaking: the dictation goes on, for three hours if they want.
2. Nothing they said is lost: not when the screen locks, not when the phone runs short of anything, not when the dictation stops in a way they did not choose.
3. No length of time ends a dictation.
4. Their speech is transcribed little by little while they speak, on the phone or on a machine of their own, never by an outside service.
5. The way of working is the one of Deckle's dictation on the computer.

## Journey

| The user wants to | The product must |
| --- | --- |
| start speaking | start a dictation on one [gesture](../GLOSSARY.md#gesture) and keep the sound from the first word |
| put the phone away and keep speaking | keep listening with the screen [locked](../GLOSSARY.md#lock), for as long as they speak, and write the sound to the phone as it comes |
| stop | stop on one gesture and keep the whole [take](../GLOSSARY.md#take) |
| use what they said | give back the whole text, transcribed while they spoke |
| find an older dictation again | list their takes and play any of them back |

Otherwise, the dictation stops in a way they did not choose: everything said until then is still on the phone.

## Rules

1. What the product shows is its real state.
2. Whatever stops a dictation, every word said before the stop is found again in its [take](../GLOSSARY.md#take).
3. Nothing the user says leaves the phone, except for a machine of their own.

## Workflow

### Starting

When it goes well:

1. One [gesture](../GLOSSARY.md#gesture) in the application starts a dictation.
2. The product shows, in the application and in the phone's notifications, that it listens.

Otherwise:

3. The user has not allowed the product to use the microphone: no dictation starts, and the product asks for it.

### Speaking, screen locked

When it goes well:

1. The user [locks](../GLOSSARY.md#lock) the phone: the dictation goes on.
2. The sound is written to the phone as they speak: at any moment, everything said until then is kept.
3. Nothing counts down. The dictation goes on until they stop it.

### Stopping

When it goes well:

1. One gesture, in the application or in the notification, stops the dictation.
2. The [take](../GLOSSARY.md#take) is kept whole, and shown first in the list of takes.

Otherwise:

3. The phone or the product stopped the dictation: the take holds everything said until then, and the list shows it.

### Finding a take again

1. The list shows every take, newest first, with when it started and how long it lasts.
2. A touch on a take plays it back.

## Open

1. **Which phone does the user carry every day: the Pixel 6a under GrapheneOS, or the OnePlus 12?** Built today: an application for Android 14 and later, which runs on both. Depends on it: the phone the first trials run on, and the size of model it can carry.
2. **On the phone, are speech models allowed in 8-bit form (int8), against Deckle's rule of BF16, FP16 or FP32?** Options: yes, int8 on the phone; no, FP16 only (twice the size, about 1.2 GB for Parakeet Ultra). Built today: no model yet. Depends on it: the transcription brick.
3. **Where is the speech transcribed: on the phone only, on a machine of the user's own, or either, by a setting?** Built today: nothing is transcribed; the takes are kept for either way. Depends on it: the transcription brick.
4. **When the text is ready, where does it go: copied for the user to paste, or kept in the application until they take it?** Deckle puts it nowhere by itself. Built today: no text yet. Depends on it: the stop of a dictation with text.
5. **Is a take removed once its text is given back, as Deckle does, or kept?** Built today: every take is kept until the user removes it by hand outside the application. Depends on it: the list of takes and the room they take on the phone.
6. **Which gesture starts a dictation from anywhere on the phone, as Deckle's single gesture does on the computer: a button of the notification, a tile of the quick settings, the assistant gesture, a headset button?** Built today: a button in the application, and a stop button in the notification. Depends on it: starting without opening the application.
