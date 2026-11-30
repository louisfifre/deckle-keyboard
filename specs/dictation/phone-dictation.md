# Speak as long as you want, screen locked, and get back a well-framed text

> Not reviewed. Draft, not confirmed.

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

Otherwise:

5. Nothing can [transcribe][transcribe] speech, on the phone or on the machine of their own that does it: no dictation starts, and the product tells them what is missing and where to get it.
6. The user has not let the product use the [microphone][microphone]: no dictation starts, and the product asks for it.
7. No microphone can be used: no dictation starts, and the product tells them so.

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

### Finding the thread

When it goes well:

1. A glance at the phone is enough to read the last words they said, in the dictation's notification: the newest words are always in view, and the older ones make room for them.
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
2. The whole text, [rewritten][rewrite] when they chose it, is ready for them to [paste][paste] where they want, and the [product][product] tells them so in the phone's notifications. The product puts it nowhere by itself.

Otherwise:

3. Nothing was said: nothing is made ready, and whatever they had ready to paste before stays ready.
4. Part of what they said was recorded but could not be [transcribed][transcribe]: the rest is ready, and the product tells them a part is missing.
5. A rewrite fails: they still get their whole text, without that rewrite, and the product tells them.
6. The text cannot be made ready: the product tells them, and the text is not lost.
7. The phone stopped the dictation, because it ended the product, ran out of battery or ran short of room: the next time the product starts, it gives back the text of everything said until then, as said under [Nothing of what they said is lost](#nothing-of-what-they-said-is-lost).

### Choosing the rewriting

1. The [user][user] chooses once whether their [dictations][dictation] are [rewritten][rewrite], and how, by their length. The choice holds for every dictation until they change it.
2. The choice is a list of [steps][step]. Each step starts from the length the user gives it, and a step from 0 starts at the first word. A dictation shorter than the first step stays as said.
3. The steps follow their lengths: the user never orders them by hand.
4. The user can always add a step. They can remove any step while there are two or more; the other steps keep the lengths they start from. One step always remains.

## How the phone answers, where it matters most

### They are never cut off

1. The [listening][listening] ends only on the [gesture][gesture] that stops it: no length of time, no [silence][silence] and no [lock][lock] of the screen ends it.
2. The [product][product] [transcribes][transcribe] the [voice][voice] [utterance][utterance] by utterance while the [user][user] speaks; a silence ends an utterance, and the listening goes on.
3. A [hesitation][hesitation] inside a sentence does not end an utterance: the product waits for a longer silence, between two sentences, before it ends one.
4. The product always cuts the voice into utterances, the way Deckle cuts it, with the same voice detection; no setting turns the cutting off. An utterance that goes on without a silence long enough to end it is cut at its quietest moment, so that no utterance holds more than the phone's memory can transcribe at once.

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

## Open

1. **Which gesture starts and stops a dictation from anywhere on the phone, locked screen included?** Options: a tile of the quick settings, which the user reaches by pulling down from the top of any screen, locked or not, and which starts and stops with the same touch; a button of a headset; the assistant gesture. Recommended: the tile, because it is the one gesture that is the same from every screen and needs no extra device; the notification's stop button stays as a second way to stop. Built today: a button in the application, and a stop button in the notification. Depends on it: starting without opening the application.
2. **Where is the speech transcribed and the text rewritten: on the phone only, on a machine of the user's own, or either?** Recommended: on the phone, so that a dictation in the car needs no network; a machine of the user's own only if the measures of the phone show it cannot keep up with speech. Built today: nothing is transcribed. Depends on it: the transcription and the rewriting.
3. **On the phone, are speech models allowed in 8-bit form, against Deckle's rule of BF16, FP16 or FP32?** Recommended: Deckle's rule, FP16, unless the measure of the 8-bit form in French shows no loss in the text; that measure is a task of its own. Built today: no model yet. Depends on it: the size of the model the phone carries, and whether question 2 can be answered by the phone.
4. **Which phone does the user carry every day: the Pixel 6a under GrapheneOS, or the OnePlus 12?** Built today: an application for Android 14 and later, which runs on both. Depends on it: the phone the first trials run on, and the size of model it can carry.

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
