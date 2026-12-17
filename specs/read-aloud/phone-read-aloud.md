# Have a text read aloud to you, screen off, wherever it is on the phone

> Not reviewed. Draft, not confirmed.

## Need

### Context of use

1. The [user](../GLOSSARY.md#user) meets long texts on their phone: an article, a mail, a page. They would rather listen than read, often in the car or on foot, with the screen off.

### User need

1. The [user](../GLOSSARY.md#user) needs a text they meet on the phone read aloud to them, in order to take it in while their eyes and hands are busy.

### Intended outcome

1. From the text they are looking at, one [gesture](../GLOSSARY.md#gesture) starts the reading.
2. The reading goes on with the screen [locked](../GLOSSARY.md#lock), and the buttons of their headset or car pause and resume it.
3. The voice is computed on the phone, or on a machine of their own, never by an outside service.
4. The voice is pleasant enough in French to listen to for a long time.

## Open

1. **Is the reading started from "Read" in the text-selection menu and from the share sheet, in place of a notification on each copy?** Android does not let an application in the background read what the user copies (Android 10 and later). Options: yes, selection menu and share sheet; or the application becomes the user's keyboard, which can see the copies. Built today: nothing. Depends on it: how the reading starts.
2. **Which voice: Piper, Kokoro, Supertonic, or a voice computed on a machine of the user's own?** Their ear decides; no listening score exists for a French voice. Built today: nothing. Depends on it: the reading brick.
3. **Which phone does the user carry every day?** The same question as in the dictation spec: the slower phone may not keep up with the larger voices.

The journey, the rules and the workflow are written once these are answered.
