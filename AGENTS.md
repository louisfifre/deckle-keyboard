# AGENTS.md — Deckle Keyboard

> Draft, not reviewed by the maintainer.

This repository holds Deckle Keyboard, the maintainer's Android dictation app: it records speech with the screen locked, transcribes it on the phone and never loses a take. It keeps the way of working of dictation in Deckle, on the computer. As much of it as possible is a Rust core in `rust/`, which knows no platform and is tested on Windows; Kotlin keeps only what Android offers through Kotlin or Java (services, notifications, permissions, the microphone, the screen in Jetpack Compose Material 3). Its Gradle module is still `dictation`, and its application id stays `local.apps.dictation`: Android sees another id as another app, and the dictations kept on the phone would not follow.

## Rules

Application code is written here, not taken from another application: looking at how one is made is allowed, copying is not. Each brick starts from the least code that does its job, and leaves an explanation of its choices in `docs/`, in French, for the maintainer, who learns from code that exists.

The repository lives in the private git, the remote `origin`, which receives every branch and tag; GitHub, the remote `github`, receives only main and its tags. A release comes only from the publish script, and making a release or the repository public is the maintainer's decision.

Before you build or judge a screen, read the Material 3 skill, `.agents/skills/material-3/SKILL.md`, and the Material 3 pages it sends you to.

## Build

`JAVA_HOME` points to the JDK that ships with Android Studio, and `local.properties` (not versioned) names the SDK as `sdk.dir`. Then, from the root:

```
cd rust; cargo test; cd ..
.\gradlew.bat :dictation:assembleDebug
```

Gradle builds the Rust core for each Android ABI with the NDK's clang as linker (task `buildRust`), so the NDK named by `ndkVersion` and the Rust std for `aarch64-linux-android` and `x86_64-linux-android` must be installed.

The APK lands in `dictation/build/outputs/apk/debug/`. How the machine is set up: `docs/workshop-setup.md`.

`.\scripts\publish-release.ps1` builds the release APK of the version main carries and checks that it is signed by the key of the app installed on the maintainer's phone; with `-Publish` it uploads it as a GitHub release and writes `CHANGELOG.md` from the commit history. A version is raised at the merge into main, in `dictation/build.gradle.kts` and with its tag `dictation-vX.Y.Z`; the script never raises one.

`.\scripts\check-on-emulator.ps1` runs the recorder's checks on the emulator, always with `-no-audio`, and leaves an MP4 and a result per check in `checks/`, which git ignores: `docs/emulator-checks.md`.

## Where the rest lives

- What each application does for the maintainer: `specs/`, one file per goal, and `specs/phone.md` for the whole.
- Why a brick is built as it is, and how to install it on the phone: `docs/`.
