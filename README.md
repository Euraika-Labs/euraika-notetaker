<p align="center">
  <a href="https://www.euraika-labs.net?utm_source=github&utm_medium=readme&utm_campaign=euraika-notetaker">
    <picture>
      <source media="(prefers-color-scheme: dark)" srcset="docs/assets/euraika-notetaker-banner-dark.webp">
      <img src="docs/assets/euraika-notetaker-banner-light.webp" width="880" alt="Euraika-Notetaker — Local-first AI meeting notes without a bot">
    </picture>
  </a>
</p>

<h1 align="center">Euraika-Notetaker</h1>

<p align="center">
  <strong>Private, local-first AI meeting notes — with no bot in your call.</strong><br />
  Free and open-source for Mac, Windows, Linux, iPhone and Android.
</p>

<p align="center">
  <a href="https://github.com/Euraika-Labs/euraika-notetaker/releases/latest">Download</a>
  <span> · </span>
  <a href="HowTo/README.md">How-To Guides</a>
  <span> · </span>
  <a href="docs/README.md">Help</a>
  <span> · </span>
  <a href="https://www.euraika-labs.net?utm_source=github&utm_medium=readme&utm_campaign=euraika-notetaker">Euraika Labs</a>
</p>

---

## Why Euraika-Notetaker?

Your meetings belong on your own computer — not on a third-party cloud server, and without an AI bot joining your call.

Euraika-Notetaker records your microphone and system call audio, transcribes speech, separates speakers, writes structured summaries, and lets you ask questions across all your meetings — **100% locally**. No account is required. The app only goes online to download AI models, check for updates, and (when you enable them) read your calendars or sync to your own Nowledge Mem server.

---

## Download

Get the latest release from [GitHub Releases](https://github.com/Euraika-Labs/euraika-notetaker/releases/latest):

| Platform | Download | Requirements |
| --- | --- | --- |
| **macOS** | [Euraika-Notetaker-mac-arm64.dmg](https://github.com/Euraika-Labs/euraika-notetaker/releases/latest/download/Euraika-Notetaker-mac-arm64.dmg) | Apple Silicon, macOS 14.4+, 8 GB+ RAM |
| **Windows** | [Euraika-Notetaker-windows-x64-setup.exe](https://github.com/Euraika-Labs/euraika-notetaker/releases/latest/download/Euraika-Notetaker-windows-x64-setup.exe) | Windows 10 (2004+) x64, 8 GB+ RAM |
| **Linux** | [Euraika-Notetaker-linux-x86_64-setup.AppImage](https://github.com/Euraika-Labs/euraika-notetaker/releases/latest/download/Euraika-Notetaker-linux-x86_64-setup.AppImage) | Ubuntu 22.04+ (or compatible) x64, PipeWire/PulseAudio, 8 GB+ RAM |
| **Android** | [Euraika-Notetaker-android.apk](https://github.com/Euraika-Labs/euraika-notetaker/releases/latest/download/Euraika-Notetaker-android.apk) | Android 10+ (phone companion over local Wi-Fi) |
| **iPhone** | [Euraika-Notetaker-ios-unsigned.ipa](https://github.com/Euraika-Labs/euraika-notetaker/releases/latest/download/Euraika-Notetaker-ios-unsigned.ipa) | iOS 26+ (re-sign or install via Xcode; see [ios/README.md](ios/README.md)) |

Installed desktop apps check for updates automatically and install them the next time you quit.

---

## Features

### Recording, transcription & AI notes
- **No bot in your call:** captures your microphone and system audio locally on separate tracks.
- **Live & post-call transcription:** uses **Parakeet TDT 0.6B v3** (25 European languages), **Whisper** (`whisper.cpp`, 99 languages), and **Apple SpeechAnalyzer** on supported Macs. Slower machines record smoothly and transcribe right after the meeting ends.
- **Multilingual & Auto mode:** pick a fixed language or use **Auto**, which follows each participant in their own language — even when speakers switch languages mid-call.
- **Speaker recognition:** identifies speaker names from Zoom, Teams, and Meet, and separates voices with **TitaNet Large (NVIDIA, CC BY 4.0)** (via ONNX Runtime).
- **Local summaries & Ask:** runs open-weight models (Gemma 4, gpt-oss, or Qwen3 via `llama.cpp`) tuned to your hardware to write summaries and answer questions across a single meeting, a folder, or your entire library — with clickable source links.
- **Smart call reminders & auto-stop:** offers to start recording when a call begins (never records without your click) and stops automatically when the call ends.
- **Import audio & Granola notes:** transcribe existing MP3/M4A/WAV files or import meetings from Granola.

### Calendars (multi-account, cross-platform)
- **Combine multiple calendars at once** across **Mac, Windows, and Linux**:
  - **Mac Calendar** (macOS system calendars)
  - **CalDAV accounts** — sign in directly to Infomaniak, iCloud, Nextcloud, Fastmail, and any RFC 4791 CalDAV server (passwords stored strictly in your OS keychain)
  - **ICS calendar links** — connect Microsoft 365 / Outlook or Google Calendar via a published/secret `.ics` link without needing an Azure app registration or IT approval
- Toggle individual calendars on or off, or hide events without a call link. See **[HowTo/calendars.md](HowTo/calendars.md)**.

### Phone companion (iPhone & Android)
- Record in-person meetings from your phone (with iOS Live Activity / lock-screen controls or Android foreground service).
- Pair over local Wi-Fi using a 6-digit code (encrypted with Noise/CPace, advertised via Bonjour/mDNS). Recordings transfer straight to your desktop for local transcription and summary — nothing touches the cloud. See **[HowTo/phone-companion.md](HowTo/phone-companion.md)**.

### Integrations & data ownership
- **Nowledge Mem sync:** automatically send finished meetings (summary, notes, attendees, transcript) to a local or remote Nowledge Mem server. See **[HowTo/nowledge-mem.md](HowTo/nowledge-mem.md)**.
- **Local MCP server:** connect Claude, Cursor, or other AI apps locally (off by default; read-only by default, with an optional write switch where deletions always go to Trash).
- **Auto-export to Markdown / Obsidian:** automatically keep an up-to-date Markdown copy of every meeting in any folder, such as an Obsidian vault.
- **Raycast & Hermes:** built-in integrations in [`integrations/raycast`](integrations/raycast) and [`integrations/hermes`](integrations/hermes).
- **Portable backups:** export and restore all meetings, notes, transcripts, and audio as a single cross-platform `.zip` file. See **[HowTo/backup-and-import.md](HowTo/backup-and-import.md)**.

---

## How-To Guides

Step-by-step guides with screenshots live in **[HowTo/](HowTo/README.md)**:

- **[Connect calendars](HowTo/calendars.md)** — Mac Calendar, CalDAV (Infomaniak, iCloud, Nextcloud, Fastmail), Microsoft 365 / Outlook & Google ICS links
- **[Pair the Phone Companion](HowTo/phone-companion.md)** — iPhone & Android setup over local Wi-Fi
- **[Sync with Nowledge Mem](HowTo/nowledge-mem.md)** — local or remote server configuration
- **[Connect AI apps (MCP), Obsidian & Raycast](HowTo/integrations.md)** — local MCP server and Markdown auto-export
- **[Import, backup & restore](HowTo/backup-and-import.md)** — Granola import, audio upload, ZIP backup & data locations
- **[Recording, models & troubleshooting](HowTo/recording-and-troubleshooting.md)** — Mac permissions, models, Linux Bluetooth headsets, updates & logs

---

## How it works

1. **Record:** captures your microphone and system call audio locally while you take notes.
2. **Transcribe:** runs `whisper.cpp` (Parakeet / Whisper) and, on supported Macs, Apple SpeechAnalyzer.
3. **Summarize & Ask:** runs a local open-weight LLM through `llama.cpp` over your SQLite meeting library.

<details><summary><strong>Where your data is stored</strong></summary>

| Platform | Folder |
| --- | --- |
| **Mac** | `~/Library/Application Support/Euraika-Notetaker` |
| **Windows** | `%APPDATA%\Euraika-Notetaker` |
| **Linux** | `~/.config/Euraika-Notetaker` (or `$XDG_CONFIG_HOME/Euraika-Notetaker`) |

Inside this folder you'll find `euraika-notetaker.db`, `settings.json`, saved audio recordings, downloaded models, and `logs/`. On first launch after upgrading from an older Yogurt install, an existing `Yogurt` folder is automatically migrated to `Euraika-Notetaker`.

</details>

---

## FAQ

<details><summary><strong>Does Euraika-Notetaker join my meetings?</strong></summary>

<br>

> No. It records your microphone and system audio directly on your computer. No bot joins the call, so remember to let other participants know you're recording.

</details>

<details><summary><strong>Does it work completely offline? Is it safe for confidential meetings?</strong></summary>

<br>

> Yes. After the one-time model download, recording, transcription, summaries, and Ask all run locally on your computer. Euraika-Notetaker has no cloud server receiving your audio or notes, and there is no telemetry. You can also turn off saving audio files in **Settings**.

</details>

<details><summary><strong>How much RAM do I need?</strong></summary>

<br>

> At least 8 GB. During setup, Euraika-Notetaker benchmarks your hardware and picks the best speech and notes models your machine can run smoothly. With 16 GB or more, it runs a larger notes model for higher-quality summaries.

</details>

<details><summary><strong>Which languages are supported?</strong></summary>

<br>

> Transcription supports **99 languages** (Parakeet TDT 0.6B v3 for 25 European languages, Whisper for the rest), plus an **Auto** mode that handles multilingual meetings. Summaries follow the meeting language or a language you choose in **Settings → Recording & notes**. The app interface is available in **32 languages**.

</details>

<details><summary><strong>How do I connect my calendars (Infomaniak, Microsoft 365, Google, Mac)?</strong></summary>

<br>

> Open **Settings → Connections → Calendars**. On Mac, allow Calendar access to include your Apple Calendar accounts. On Mac, Windows, and Linux, you can also sign into one or more **CalDAV** accounts (such as Infomaniak, iCloud, Nextcloud, or Fastmail) and add **ICS calendar links** (such as a published Microsoft 365 / Outlook calendar or Google Calendar secret iCal address). See [HowTo/calendars.md](HowTo/calendars.md) for detailed instructions and screenshots.

</details>

<details><summary><strong>How does the local MCP server work for AI apps?</strong></summary>

<br>

> MCP access is off by default. Enable it in **Settings → Connections → AI apps** and copy the helper command into Claude, Cursor, or another MCP client. It runs over a local `0600` Unix socket (Mac/Linux) or per-launch named pipe (Windows). Access is read-only unless you also enable the write switch (deleted meetings always go to Trash). Note that once connected, an AI app may send whatever it reads to its own cloud model.

</details>

<details><summary><strong>Can I transcribe an existing audio file or import from Granola?</strong></summary>

<br>

> Yes. Upload an MP3, M4A, or WAV file to transcribe and summarize it locally, or import existing meetings from Granola under **Settings → Storage & backup**.

</details>

---

## Support & Development

- **Guides & help:** [HowTo/README.md](HowTo/README.md) · [docs/README.md](docs/README.md)
- **Report a bug:** [GitHub Issues](https://github.com/Euraika-Labs/euraika-notetaker/issues)
- **Build from source:** [docs/building.md](docs/building.md)
- **Contributing:** [CONTRIBUTING.md](CONTRIBUTING.md)

---

Forked from [FrigadeHQ/yogurt](https://github.com/FrigadeHQ/yogurt) and maintained by [Euraika Labs](https://www.euraika-labs.net?utm_source=github&utm_medium=readme&utm_campaign=euraika-notetaker). Licensed under the [MIT License](LICENSE).
