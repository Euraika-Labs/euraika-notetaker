# How to sync meetings with Nowledge Mem

Euraika-Notetaker can automatically push finished meetings — title, summary, your notes, attendees, and transcript — to a [Nowledge Mem](https://nowledge.co) server as threads and memories.

## Setup

1. Open **Settings → Connections → Nowledge Mem**.
2. Enter your Nowledge Mem **Server URL** (for example `http://127.0.0.1:14242` for a local server, or `http://192.168.1.20:14242` / `https://…` for a server on your LAN or VPN).
3. If your server requires authentication, enter your **API key** (stored in the system keychain where available).
4. Optionally pick the **Space** where meetings should be stored (for example `default` or a dedicated meetings space).
5. Click **Test connection** to verify Euraika-Notetaker can reach the server, then turn sync **On**.

![Nowledge Mem settings in Settings → Connections](images/nowledge-mem-settings.png)

## How syncing works

- After a meeting finishes and its summary is generated, Euraika-Notetaker sends it to Nowledge Mem in the background.
- You can also sync or re-sync an existing meeting manually from its note screen.
- Deleted meetings (in the Trash) are not synced.
- If the Nowledge Mem server is temporarily unreachable, your local meeting is unaffected and can be synced once the server is back.
