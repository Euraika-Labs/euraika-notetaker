# How to pair and use the Phone Companion

Euraika-Notetaker has iPhone and Android companion apps for recording in-person meetings. Recordings transfer directly over your local Wi-Fi network to your desktop — no cloud server sits in between.

## Requirements

- Desktop and phone on the **same local Wi-Fi network**.
- Desktop and phone running the **same version** of Euraika-Notetaker (pairing uses version-bound Noise/CPace keys).
- On Windows and Linux, the phone companion server is currently enabled with the environment variable `EURAIKA_NOTETAKER_PHONE=1`. On Mac it works out of the box.

## Pairing your phone

1. On your desktop, open **Settings → Connections → Phone** (or the Phone pairing option) and start pairing.
2. Desktop advertises itself on your local network (`_notetaker._tcp` via Bonjour/mDNS) and displays a **6-digit pairing code**.
3. Open **Euraika-Notetaker** on your iPhone or Android phone and choose **Pair with desktop**.
4. Select your computer when it appears and enter the **6-digit code**.
5. Once paired, the desktop and phone share an encrypted local channel.

## Recording & syncing

- Record directly from your phone (including from the lock screen / Live Activity on iPhone or foreground notification on Android).
- When you finish a recording and your phone is on the same Wi-Fi as your desktop, the audio transfers automatically to Euraika-Notetaker on your computer, where it is transcribed and summarized locally.

## Installing the phone apps

Download the latest release from [GitHub Releases](https://github.com/Euraika-Labs/euraika-notetaker/releases/latest):

- **Android (10+):** install `Euraika-Notetaker-android.apk`.
- **iPhone (iOS 26+):** install `Euraika-Notetaker-ios-unsigned.ipa` by re-signing or building with Xcode (see `ios/README.md`).

## Troubleshooting

- **Phone cannot find desktop:** verify both devices are on the same Wi-Fi (guest networks and corporate Wi-Fi often isolate clients and block mDNS/Bonjour).
- **Pairing fails immediately:** check that both apps are on the exact same version.
