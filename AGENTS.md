# AGENTS.md — android-apps

> Draft, not reviewed by the maintainer.

This repository holds the maintainer's own Android applications, one Gradle module per application, built for his phone and installed by hand. As much of each application as possible is a Rust core in `rust/`, which knows no platform and is tested on Windows; Kotlin keeps only what Android offers through Kotlin or Java (services, notifications, permissions, the microphone, the screen in Jetpack Compose Material 3). The first is `dictation`: it records speech with the screen locked and never loses a take. Every application keeps the way of working of its counterpart in Deckle, on the computer.

## Rules

Application code is written here, not taken from another application: looking at how one is made is allowed, copying is not. Each brick starts from the least code that does its job, and leaves an explanation of its choices in `docs/`, in French, for the maintainer, who learns from code that exists.

Nothing is published: no store, no remote, until the maintainer says so.

Before you build or judge a screen, read the Material 3 skill, `.agents/skills/material-3/SKILL.md`, and the Material 3 pages it sends you to.

## Build

`JAVA_HOME` points to the JDK that ships with Android Studio, and `local.properties` (not versioned) names the SDK as `sdk.dir`. Then, from the root:

```
cd rust; cargo test; cd ..
.\gradlew.bat :dictation:assembleDebug
```

Gradle builds the Rust core for each Android ABI with the NDK's clang as linker (task `buildRust`), so the NDK named by `ndkVersion` and the Rust std for `aarch64-linux-android` and `x86_64-linux-android` must be installed.

The APK lands in `dictation/build/outputs/apk/debug/`. How the machine is set up: `docs/workshop-setup.md`.

`.\scripts\check-on-emulator.ps1` runs the recorder's checks on the emulator, always with `-no-audio`, and leaves an MP4 and a result per check in `checks/`, which git ignores: `docs/emulator-checks.md`.

## Where the rest lives

- What each application does for the maintainer: `specs/`, one file per goal, and `specs/phone.md` for the whole.
- Why a brick is built as it is, and how to install it on the phone: `docs/`.
