# AGENTS.md — android-apps

> Draft, not reviewed by the maintainer.

This repository holds the maintainer's own Android applications, one Gradle module per application, built for his phone and installed by hand. The first is `dictation`: it records speech with the screen locked and never loses a take. Every application keeps the way of working of its counterpart in Deckle, on the computer.

## Rules

Application code is written here, not taken from another application: looking at how one is made is allowed, copying is not. Each brick starts from the least code that does its job, and leaves an explanation of its choices in `docs/`, in French, for the maintainer, who learns from code that exists.

Nothing is published: no store, no remote, until the maintainer says so.

## Build

`JAVA_HOME` points to the JDK that ships with Android Studio, and `local.properties` (not versioned) names the SDK as `sdk.dir`. Then, from the root:

```
.\gradlew.bat :dictation:testDebugUnitTest :dictation:assembleDebug
```

The APK lands in `dictation/build/outputs/apk/debug/`. How the machine is set up: `docs/workshop-setup.md`.

## Where the rest lives

- What each application does for the maintainer: `specs/`, one file per goal, and `specs/phone.md` for the whole.
- Why a brick is built as it is, and how to install it on the phone: `docs/`.
