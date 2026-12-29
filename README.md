# MallCast Offline Android

A standalone Android signage player. It does not connect to the MallCast website, database, APIs, or service worker.

## First build

- Android 10 (API 29) minimum.
- Import images and videos using Android's file picker, including files on a USB drive.
- Imported media is copied into app-private local storage, so the USB drive can be removed after import.
- Fullscreen continuous playback; videos advance when finished and images display for 10 seconds.
- Stop playback, import more media, or clear the local playlist.

## Build

Pushes to `main` and manual workflow runs build a debug APK. Download it from the repository's **Actions** tab, open the successful workflow run, and download the `mallcast-offline-debug-apk` artifact.

For a local build, use JDK 17 and Gradle 8.9:

```bash
gradle assembleDebug
```

APK output: `app/build/outputs/apk/debug/app-debug.apk`.

## Current limitations

This is the first functional baseline. It currently uses filename order, a fixed 10-second image duration, and does not yet implement boot auto-start or a configurable playlist editor. The debug APK is for installation/testing; prepare a separately signed release build for distribution.
