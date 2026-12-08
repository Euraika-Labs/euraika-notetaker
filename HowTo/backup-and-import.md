# How to import notes, back up & restore

## Import from Granola

Euraika-Notetaker can import your existing meetings from Granola:

1. Open **Settings → Storage & backup → Import**.
2. Choose **Granola** and either sign in via OAuth or select an exported Granola CSV file.
3. Imported meetings appear alongside your local meetings and become searchable in Ask/Chat.

## Import an audio file

Already have a recording (`.mp3`, `.m4a`, `.wav`, …)?

- Drop the audio file into Euraika-Notetaker (or use the import audio action) to transcribe and summarize it locally, just like a live meeting.

## Backup to a ZIP file

1. Finish any active recording.
2. Open **Settings → Storage & backup → Backup**.
3. Click **Export backup** to save all meetings, notes, transcripts, and audio recordings into a single `.zip` file.
   - Meetings in the Trash are not included.

![Export backup and Import notes in Settings → Storage & backup](images/backup-settings.png)

## Restore on the same or another computer

1. Open **Settings → Storage & backup → Backup**.
2. Click **Import backup** and select your `.zip` file.
3. Missing meetings are added; existing meetings are left untouched. Backups work across **Mac, Windows, and Linux**.

## Where your data lives

| Platform | Data folder |
| --- | --- |
| **Mac** | `~/Library/Application Support/Euraika-Notetaker` |
| **Windows** | `%APPDATA%\Euraika-Notetaker` |
| **Linux** | `~/.config/Euraika-Notetaker` (or `$XDG_CONFIG_HOME/Euraika-Notetaker`) |

Inside this folder you will find `euraika-notetaker.db` (SQLite database), `settings.json`, your recordings, downloaded AI models, and `logs/`.
