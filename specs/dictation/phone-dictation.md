# Speak as long as you want, screen locked, and get back a well-framed text

> Not reviewed. Draft, not confirmed.
>
> The rules marked *(11 December)* were written for the base of the keyboard, from the maintainer's words of 10 and 11 December 2026, and are not reviewed by him either.

This spec starts from [Deckle's dictation spec][deckle-spec], which says how dictation works on the computer. It keeps Deckle's need, rules and words wherever the phone is used the same way. Where the phone is used otherwise, the difference is said once, with its reason, under [Where the phone differs from Deckle](#where-the-phone-differs-from-deckle).

## Need

### Context of use

1. The [user][user] thinks aloud, sometimes for hours. They talk about what passes before their eyes, one [subject][subject] then another, often while doing something else: walking, driving, working with their hands. They have their phone with them; they put it in a pocket and the screen [locks][lock]. On the computer they dictate with Deckle. What they say belongs to no [application][application].

### User need

1. The [user][user] needs to start the [listening][listening] and stop attending to it, in order to get back everything they said in a well-framed text that they put wherever they want.

### Intended outcome

1. One [gesture][gesture] starts the [listening][listening] from anywhere, and the same one stops it.
2. While they speak, nothing asks for their attention and nothing rushes them.
3. They are never cut off: the listening goes on through a [hesitation][hesitation] or a [silence][silence], however long, and with the screen [locked][lock] in a pocket.
4. Only their [voice][voice] counts: a rub or a [noise][noise] around them does not pass for speech.
5. Three hours hold up as well as two minutes, and nothing of what they said is lost, whatever the phone does meanwhile.
6. They change subject, [pause][pause], resume: the [change of subject][change-of-subject] is marked automatically or by one gesture of theirs, and the text keeps these separations.
7. To find their thread again, their last words read at a glance, without hiding what they are doing.
8. The [transcription][transcribe] says what they said and what they meant, and nothing they did not say.
9. What they say is transcribed on the phone or on a machine of their own, never by an outside service.
10. At the end they have the text, and nothing else: the sound of what they said does not stay on the phone.
11. The experience is the same on the computer and on the phone.

## Journey

| The user wants to | The product must |
| --- | --- |
| start speaking from wherever they are, without leaving what they do | start the [dictation][dictation] on one [gesture][gesture], the same across the [system][system], and leave them where they were |
| put the phone away and think aloud for as long as it takes | keep [listening][listening] with the screen [locked][lock], without asking for anything, without cutting them on a [pause][pause] or a [hesitation][hesitation], and take only their [voice][voice] |
| find their thread again | show their last words at a glance, out of the way of what they are doing |
| stop listening for a while, then go on | [suspend][suspend] the dictation and take it up again in the same text *(11 December)* |
| dictate into the field they are typing in | start and stop the dictation from a [bar under that field][keyboard-bar], and keep it going wherever they go next *(11 December)* |
| change subject, pause, resume | mark the [change of subject][change-of-subject] automatically or on one gesture of theirs, and keep these separations in the text |
| stop and use what they said | stop on the same gesture, and have the whole text ready, framed, for them to put where they want |
| choose once how their dictations are [rewritten][rewrite] | apply that choice to every dictation, without asking again |

Thinking aloud, finding the thread and changing subject happen together, while the dictation runs.

## Rules

1. [What the product shows is its real state.][rules]
2. [Everything the product tells the user reaches them with animations off as well.][rules]
3. [Everything the product tells the user reaches them with colours off as well.][rules]
4. Whatever stops a [dictation][dictation], what was said in it is found again, and the [product][product] says so when it gives it back, and when only part of it came back.
5. [Smoothed][smooth] or not, the [transcription][transcribe] keeps what the [user][user] said and what they meant.
6. Nothing the user says leaves the phone, except for a machine of their own.

## Workflow

### Starting

When it goes well:

1. From wherever they are, screen locked or not, one [gesture][gesture] starts a [dictation][dictation].
2. Nothing is taken from what they were doing: they go on with it.
3. The first words they say after the gesture are in the text: they wait for no signal to speak.
4. The [product][product] shows them that it [listens][listening], in the phone's notifications.
5. *(11 December)* One dictation runs at a time, whatever door started it: the application, the tile of the quick settings, the [keyboard bar][keyboard-bar] or the notification. Every door shows the same state, and each can stop the dictation another one started.

Otherwise:

5. Nothing can [transcribe][transcribe] speech, on the phone or on the machine of their own that does it: no dictation starts, and the product tells them what is missing and where to get it.
6. The user has not let the product use the [microphone][microphone]: no dictation starts, and the product asks for it.
7. No microphone can be used: no dictation starts, and the product tells them so.
8. *(11 December)* Android refuses the keyboard bar the microphone: the dictation starts the way the tile starts it, through a window that shows for an instant and closes.

### Speaking

When it goes well:

1. The user [locks][lock] the phone and puts it away: the [dictation][dictation] goes on.
2. The dictation goes on until they stop it, however long they are [silent][silence]: nothing counts down, and they never make a sound to keep it going.
3. A [hesitation][hesitation], a stammer or a silence in the middle of a sentence never splits the sentence in the text.
4. Only their [voice][voice] adds text: no other sound around them does.
5. Nothing the [product][product] shows presses them or asks for a [gesture][gesture].
6. Three hours go as two minutes: the same gestures, nothing slows down, and the phone's memory holds.

Otherwise:

7. The product hears no voice from them in the first seconds of the dictation: it tells them once, and the dictation goes on.
8. A call or another application takes the [microphone][microphone]: the dictation goes on without what is said meanwhile, the product shows that the microphone is taken, and the dictation hears them again once it is given back.

### Suspending

*(11 December)* When it goes well:

1. One [gesture][gesture] [suspends][suspend] the dictation: the [microphone][microphone] is given back to the phone, and nothing said meanwhile is heard.
2. One gesture takes it up again, from the notification with the screen [locked][lock] as well, however long it was suspended, and without unlocking even when the phone hides the content of notifications on the locked screen.
3. A suspended dictation stays one dictation: one text, where what is said after the suspension starts a new paragraph, and two words said on either side of it are never joined in one [utterance][utterance].
4. While it is suspended, the notification says so and keeps the last words; the gesture that stops it works as when it listens.

Otherwise:

5. The microphone cannot be opened again at the resumption: the dictation stops, its text is made from what was heard, and the product tells them the microphone did not open.

### Finding the thread

When it goes well:

1. A glance at the phone is enough to read the last words they said, in the dictation's notification: the newest words are always in view, and the older ones make room for them. *(11 December)* The notification shows no duration; its buttons suspend or resume, and stop.
2. On the [locked][lock] screen, the notification shows their words when the phone's own setting shows the content of notifications there, and only that it listens otherwise.
3. When their text is [rewritten][rewrite] while they speak, what they are reading does not move.

Otherwise:

4. A rewrite fails: they keep the text they were reading.

### Changing subject

When it goes well:

1. They change [subject][subject], [pause][pause] and resume without taking the phone out.
2. The [change of subject][change-of-subject] is marked automatically, or by one [gesture][gesture] of theirs.
3. The text keeps each subject apart.

### Stopping

When it goes well:

1. The same [gesture][gesture] stops the [dictation][dictation] at once: the last words said before it are in the text, and nothing said after it is.
2. *(11 December)* The whole text, [rewritten][rewrite] when they chose it, is put on the phone's clipboard, ready for them to [paste][paste] where they want, unless they turned that off; the product writes it into no field by itself. The dictation's own notification then says, in one line, that the text is copied: no second notification appears, nothing rings, and the notification does not reach a watch.
3. *(11 December)* The whole text is copied and pastes whole, however long the dictation was: three hours of speech hold.
4. *(11 December)* When the dictation was stopped from the tile, the quick settings fold away, so that the user sees the notification say the text is copied.

Otherwise:

5. Nothing was said: nothing is made ready, the dictation's notification goes, and whatever they had ready to paste before stays ready.
6. Part of what they said was recorded but could not be [transcribed][transcribe]: the rest is ready, and the product tells them a part is missing.
7. A rewrite fails: they still get their whole text, without that rewrite, and the product tells them.
8. The text cannot be made ready, or the phone refuses to copy it: the product tells them, and the text is not lost.
9. The phone stopped the dictation, because it ended the product, ran out of battery or ran short of room: the next time the product starts, it gives back the text of everything said until then, as said under [Nothing of what they said is lost](#nothing-of-what-they-said-is-lost).

### The keyboard bar

*(11 December)* When it goes well:

1. Once the user has chosen the [keyboard bar][keyboard-bar] as their keyboard, it shows under the field they type in: no keys, a microphone, and a button back to the keyboard they used before.
2. The microphone starts the dictation; while the dictation runs, it becomes the stop button in the same place, and the button that [suspends][suspend] it shows beside it. The bar shows the last words, and no duration, no sound level and no word of state.
3. The dictation goes on when the keyboard folds, when the user switches to another keyboard, leaves the application or [locks][lock] the phone; when the bar shows again, it shows the dictation as it stands.
4. The product never chooses its keyboard for the user. While another keyboard is chosen, the bar does not run and loads nothing.

### Choosing the rewriting

1. The [user][user] chooses once whether their [dictations][dictation] are [rewritten][rewrite], and how, by their length. The choice holds for every dictation until they change it.
2. The choice is a list of [steps][step]. Each step starts from the length the user gives it, and a step from 0 starts at the first word. A dictation shorter than the first step stays as said.
3. The steps follow their lengths: the user never orders them by hand.
4. The user can always add a step. They can remove any step while there are two or more; the other steps keep the lengths they start from. One step always remains.

## How the phone answers, where it matters most

### They are never cut off

1. The [listening][listening] ends only on the [gesture][gesture] that stops it: no length of time, no [silence][silence] and no [lock][lock] of the screen ends it.
2. The [product][product] [transcribes][transcribe] the [voice][voice] [utterance][utterance] by utterance while the [user][user] speaks; a silence ends an utterance, and the listening goes on.
3. Only Silero, the voice detection model, judges what is [voice][voice]; the sound level never does.
4. A silence of the cut length ends an utterance, 1 s unless the user sets another: its text joins the text before it with a space. The cut length is the same however long the utterance has lasted.
5. When the voice resumes after a [pause][pause] of the paragraph length, 5 s unless the user sets another, its text starts a new paragraph. The paragraph length is always longer than the cut length. This paragraph is the only structure the transcription gives the text; the rest belongs to the [rewrite][rewrite].
6. The product always cuts the voice into utterances, the way Deckle cuts it; no setting turns the cutting off. An utterance that reaches the most audio the speech model takes at once is cut at its quietest moment and joined with a space, with no trace in the text, so that no utterance holds more than the phone's memory can transcribe at once.

### Nothing of what they said is lost

1. While the [user][user] speaks, the [product][product] keeps on the phone the sound of the [dictation][dictation] and the text [transcribed][transcribe] so far, protected so that only the user can read them.
2. Keeping them never makes the [listening][listening] wait.
3. Once the text is given back, or the dictation is thrown away, the product removes what it kept.
4. When a dictation ended before its text was given back, the next time the product starts it transcribes again what it kept, takes the kept text where the sound gives none, and tells the user what came back.

### The sound it hears

1. The product takes the sound of the [microphone][microphone] as raw as the phone gives it: without the noise reduction, the level control or the change of rate that Android can apply before handing it over. What the transcription needs, the product makes from that sound itself.

## Where the phone differs from Deckle

Each difference holds because the phone is used otherwise than the computer; everything else is as in Deckle.

1. **The screen is locked and the phone is in a pocket.** The listening goes on with the screen locked, and the dictation shows itself in the phone's notifications instead of over the user's windows: on a phone, the notifications are what stays in view over everything, locked screen included.
2. **The phone can end the product on its own.** It ends applications to save battery or memory, and it can run out of battery or room during hours of speech. Deckle's rule that nothing is lost holds the same way, and the phone meets the case far more often.
3. **The gesture is one the phone offers.** The single gesture that starts and stops a dictation is one the phone offers from anywhere, locked screen included; which one is under Open.
4. **The phone holds little memory.** Cutting the voice into utterances, which Deckle does to transcribe while the user speaks, is also what lets the phone transcribe hours of speech: no utterance may outgrow what the phone can transcribe at once. So the voice is always cut, and no setting turns the cutting off.
5. **The microphone is shared with the phone's calls and assistant.** Android gives silence to the dictation while another use holds the microphone; the product says so rather than appear to listen.
6. **Android changes the sound before handing it over, unless asked not to.** The product asks for the raw sound and makes what the transcription needs itself, because the user wants their own sound, not one the phone has reworked.
7. **The phone may lack the power to transcribe.** The transcription runs on the phone or on a machine of the user's own, never on an outside service; which one is under Open.

The rule of Deckle's spec on the [fold][fold] that holds the steps is left out: where the steps sit on the phone's screen follows Android's conventions, and the choice they express is the same.

## Limits

1. A dictation's sound is not something the user keeps: it exists on the phone only so that nothing is lost until its text is given back. The product offers no list of past dictations and no way to listen to one again.
2. Turning a recording the user already has into text is another goal, which Deckle serves on the computer; this one starts from the user's voice.
3. While another use holds the microphone, what the user says is not heard: Android gives the dictation silence, and no answer can bring those words back.
4. *(11 December)* Android carries a copied text from one application to another in one transfer, of about a million bytes. Measured on the emulator: 521,189 characters, nine hours of speech, copy and come back whole; 1,042,379 characters are refused. Past that ceiling the product says the copy was refused, and the text stays in the application.

## Open

1. **Which gesture starts and stops a dictation from anywhere on the phone, locked screen included?** Options: a tile of the quick settings, which the user reaches by pulling down from the top of any screen, locked or not, and which starts and stops with the same touch; a button of a headset; the assistant gesture. Recommended: the tile, because it is the one gesture that is the same from every screen and needs no extra device; the notification's stop button stays as a second way to stop. Built today *(11 December)*: the tile, a button in the application, the [keyboard bar][keyboard-bar], and the notification's buttons, which suspend, resume and stop. Depends on it: starting without opening the application.
2. **Where is the speech transcribed and the text rewritten: on the phone only, on a machine of the user's own, or either?** Recommended: on the phone, so that a dictation in the car needs no network; a machine of the user's own only if the measures of the phone show it cannot keep up with speech. Built today *(11 December)*: the speech is transcribed on the phone's processor, utterance by utterance; nothing is rewritten. Depends on it: the transcription and the rewriting.
3. **On the phone, are speech models allowed in 8-bit form, against Deckle's rule of BF16, FP16 or FP32?** Recommended: Deckle's rule, FP16, unless the measure of the 8-bit form in French shows no loss in the text; that measure is a task of its own. Built today *(11 December)*: the encoder in FP16, the decoder in FP32. Depends on it: the size of the model the phone carries, and whether question 2 can be answered by the phone.
4. **Which phone does the user carry every day: the Pixel 6a under GrapheneOS, or the OnePlus 12?** Built today: an application for Android 14 and later, which runs on both; *(11 December)* the one installed is on the OnePlus 12. Depends on it: the phone the first trials run on, and the size of model it can carry.

[deckle-spec]: ../../../deckle/specs/dictation/deckle-dictation.md
[rules]: ../../../deckle/specs/deckle.rules.md
[user]: ../GLOSSARY.md#user
[gesture]: ../GLOSSARY.md#gesture
[lock]: ../GLOSSARY.md#lock
[application]: ../../../deckle/specs/GLOSSARY.md#application
[dictation]: ../../../deckle/specs/GLOSSARY.md#dictation
[fold]: ../../../deckle/specs/GLOSSARY.md#fold
[microphone]: ../../../deckle/specs/GLOSSARY.md#microphone
[paste]: ../../../deckle/specs/GLOSSARY.md#paste
[product]: ../../../deckle/specs/GLOSSARY.md#product
[rewrite]: ../../../deckle/specs/GLOSSARY.md#rewrite
[smooth]: ../../../deckle/specs/GLOSSARY.md#smooth
[step]: ../../../deckle/specs/GLOSSARY.md#step
[system]: ../../../deckle/specs/GLOSSARY.md#system
[transcribe]: ../../../deckle/specs/GLOSSARY.md#transcribe
[change-of-subject]: ../../../deckle/specs/dictation/GLOSSARY.md#change-of-subject
[hesitation]: ../../../deckle/specs/dictation/GLOSSARY.md#hesitation
[listening]: ../../../deckle/specs/dictation/GLOSSARY.md#listening
[noise]: ../../../deckle/specs/dictation/GLOSSARY.md#noise
[pause]: ../../../deckle/specs/dictation/GLOSSARY.md#pause
[silence]: ../../../deckle/specs/dictation/GLOSSARY.md#silence
[subject]: ../../../deckle/specs/dictation/GLOSSARY.md#subject
[utterance]: ../../../deckle/specs/dictation/GLOSSARY.md#utterance
[voice]: ../../../deckle/specs/dictation/GLOSSARY.md#voice
[suspend]: ../GLOSSARY.md#suspend
[keyboard-bar]: ../GLOSSARY.md#keyboard-bar
