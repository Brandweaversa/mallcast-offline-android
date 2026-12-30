# MallCast Offline Android

A standalone native Android digital-signage player for Android 10 and newer. It does not connect to the MallCast website, database, APIs, or service worker and requests no internet permission.

## Included functionality

- Import multiple images and videos directly from a USB drive using Android's system file picker.
- Upload images and videos from a phone or laptop over the same local Wi-Fi/hotspot using a six-digit PIN.
- View and remove playlist items, or clear the playlist, from the local Wi-Fi management page.
- Store uploaded media in the same app-private playlist used by the offline player; no internet connection is required.
- Copy imported files into the app's private storage. The USB drive can be removed after the import completes.
- Keep the playlist locally between app launches and device restarts.
- Play a continuous, looping fullscreen playlist.
- Advance videos automatically when each video finishes.
- Configure image display duration from 1 to 300 seconds.
- Choose import order, alphabetical A–Z, or alphabetical Z–A.
- Reorder individual items with the up/down controls when using Import order.
- Remove individual items or clear the entire local playlist.
- Display local file names, media type, and file size in the playlist manager.
- Keep the screen awake during playback.

## Build an installable APK

A GitHub Actions workflow builds a debug APK whenever code is pushed to main, and can also be started manually:

1. Open the repository's Actions tab.
2. Select Build MallCast Offline APK.
3. Open the latest successful run.
4. Download the mallcast-offline-debug-apk artifact.
5. Extract the APK and install it on the Android TV box. If Android asks, allow installation from that file manager.

For a local build, use JDK 17 and Gradle 8.9:

    gradle assembleDebug

APK output: app/build/outputs/apk/debug/app-debug.apk.

## USB import notes

Connect the USB drive to the TV box, choose Import USB media, browse to the USB drive in Android's file picker, select one or more supported image/video files, and confirm. Wait for the import confirmation before removing the drive. Imported files are copied into app-private storage, not played from the removable drive.

Supported formats include common JPG/JPEG, PNG, WebP and GIF images, plus MP4, M4V, 3GP and WebM video. Actual video codec support depends on the Android device's media decoders.

## Important deployment notes

- This is an offline-first player. Local Wi-Fi Setup runs a PIN-protected HTTP media manager on port 8765 for devices on the same local network; it does not require internet access or cloud services.
- The current build opens to its local playlist manager. Android TV manufacturers and kiosk launchers handle automatic launch after reboot differently; configure MallCast Offline as the kiosk/launcher app on the device if unattended auto-launch is required.
- The Actions artifact is a debug-signed APK for testing. A production release should be built and signed with a private release key before broad distribution. Never commit the signing key or passwords to this repository.
