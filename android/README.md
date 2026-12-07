# Euraika-Notetaker for Android

Euraika-Notetaker on your Android phone works the way the iPhone app does. It records meetings and shows a live transcript on the phone. If you also use Euraika-Notetaker on your computer, the two connect over your Wi-Fi and stay in sync, with nothing going through the internet. Notes and answers to Ask come from the computer.

## Install it

1. Download `Euraika-Notetaker-android.apk` from the latest [Euraika release](https://github.com/Euraika-Labs/euraika-notetaker/releases).
2. Open it on the phone. Android asks to allow installing apps from your browser or file manager; allow it once.
3. Open Euraika-Notetaker.

You need Android 10 or newer. For a live transcript while recording, you need Android 13 or newer with on-device speech recognition (most Pixel and Samsung phones). Without it, recording still works, and the computer writes the transcript once the recording reaches it.

## Connect it to Euraika-Notetaker on your computer (optional)

1. Open Euraika-Notetaker on your computer, go to **Settings → Phone** and click **Pair a phone**. A 6-digit code shows.
   On Windows and Linux, phone pairing is still behind a switch: start Euraika-Notetaker with `EURAIKA_NOTETAKER_PHONE=1`.
2. On the phone, open **Settings → Connect to your computer** and allow **Nearby devices**.
3. Pick your computer and type the code.

Both need to be on the same Wi-Fi. If the phone stays on "Looking for your computer…", check the computer's firewall (Windows: allow Euraika-Notetaker on private networks, and set the Wi-Fi to Private).

## For developers

The project is in this folder: `kit/` holds the app's logic as plain Kotlin, ported from `ios/EuraikaNotetakerKit` (storage, search, sync and its encryption, recording state). `app/` holds the Android app, written with Jetpack Compose.

```sh
cd android
./gradlew :kit:test          # 260 tests, including Noise/CPace test vectors from ios/Fixtures
./gradlew :app:assembleDebug # app/build/outputs/apk/debug/app-debug.apk
```

`DesktopServerInteropTests` pairs and syncs with the desktop's real companion server (`app/scripts/companion-server-harness.mjs`). It runs when `node` is on PATH and `pnpm install` has been done at the repository root, and is skipped otherwise.

Releases are signed with the keystore in the `ANDROID_KEYSTORE_BASE64` secret (plus `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`, `ANDROID_KEY_PASSWORD`). Without it, CI signs with a throwaway key, and each new build then has to be uninstalled before it can be installed.
