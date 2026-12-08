# Recording, models & troubleshooting

## Mac permissions

Open **Settings → General / Connections** (or macOS **System Settings → Privacy & Security**):

- **Microphone** *(required)*: records your voice.
- **Screen & System Audio Recording** *(required)*: captures the other participants' audio from calls.
- **Calendar** *(optional)*: shows upcoming meetings and fills in titles and attendees.
- **Notifications** *(optional)*: alerts you when a call starts so you can start recording with one click.
- **Accessibility** *(optional)*: reads speaker names from supported call apps.

Recording always waits for your click — Euraika-Notetaker never records automatically without you starting it.

![Mac permissions in Settings → Recording & notes](images/mac-permissions.png)

## Speech & notes models

![Recording & notes settings](images/recording-settings.png)

- On first launch, Euraika-Notetaker automatically picks and downloads speech and notes models suited to your computer's RAM and GPU/Apple Silicon.
- You can inspect or change the active models in **Settings → Recording & notes**.
- On slower machines where live transcription cannot keep up, recording still works normally and transcription runs automatically right after the meeting ends.
- Everything runs locally after download — no audio or transcript leaves your machine.

## Linux: Bluetooth headsets (PipeWire)

When recording from a Bluetooth headset's microphone, PipeWire switches the headset from high-quality audio (A2DP) to hands-free mode (HFP/HSP), which can momentarily interrupt call audio.

If your call drops its audio device during that switch, disable auto-switching and use your computer's built-in microphone instead. Create `~/.config/wireplumber/wireplumber.conf.d/51-no-bt-autoswitch.conf`:

```
wireplumber.settings = {
  bluetooth.autoswitch-to-headset-profile = false
}
```

Then run `systemctl --user restart wireplumber` and reconnect your headset (for WirePlumber 0.5+).

## Updates

- Installed desktop apps check GitHub Releases automatically and download updates in the background; they install the next time you quit Euraika-Notetaker.
- You can trigger a manual check under **Settings → General → Updates**.
- You can always download the latest installer directly from [GitHub Releases](https://github.com/Euraika-Labs/euraika-notetaker/releases/latest).

## Logs & reporting a bug

Logs are stored in the `logs/` folder inside your Euraika-Notetaker data directory:

- `main.log` — current session
- `main.old.log` — previous session

When opening an [issue on GitHub](https://github.com/Euraika-Labs/euraika-notetaker/issues), include your OS, Euraika-Notetaker version, steps to reproduce, and attach both log files (making sure no private meeting content is included).
