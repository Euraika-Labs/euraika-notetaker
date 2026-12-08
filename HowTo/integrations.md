# How to connect AI apps (MCP), Obsidian & Raycast

Euraika-Notetaker keeps everything on your computer, and lets you expose your meetings locally to other tools you already use.

---

## 1. AI apps via MCP (Claude, Cursor, etc.)

Euraika-Notetaker includes a local **Model Context Protocol (MCP)** server. It is off by default.

1. Open **Settings → Connections → AI apps**.
2. Turn **AI app access** on.
3. Copy the helper command shown in Settings (it launches the local `euraika-notetaker-mcp` relay).
4. Paste that command into your AI app's MCP server configuration (for example Claude Desktop, Claude Code, or Cursor).

![AI apps (MCP) toggle in Settings → Connections](images/integrations-mcp.png)

### Read-only vs. write access

- By default, MCP access is **read-only**: AI apps can search and read your meetings, summaries, notes, and transcripts, but cannot change them.
- If you want AI apps to also organize or update notes (for example folders or moving a meeting to Trash), enable the second switch in **Settings → Connections → AI apps**. Nothing is permanently deleted via MCP — deleted meetings go to the Trash.
- **Privacy note:** once connected, an AI app may send whatever meeting content it reads to its own cloud model. Turn the switch off in Euraika-Notetaker at any time to revoke access immediately.

---

## 2. Auto-export to Markdown / Obsidian

You can automatically export finished meetings as Markdown files into any folder — including an **Obsidian** vault.

1. Open **Settings → Storage & backup → Auto-export**.
2. Choose a destination folder (for example a `Meetings/` folder inside your Obsidian vault).
3. Turn auto-export on.

![Auto-export Markdown settings in Settings → Storage & backup](images/auto-export-settings.png)

Each meeting is written as a clean Markdown file with metadata, summary, your notes, and transcript. See also `integrations/obsidian/` for the Obsidian integration details.

---

## 3. Raycast & Hermes

- **Raycast:** an extension lives in `integrations/raycast/` to search and open your Euraika-Notetaker meetings from Raycast.
- **Hermes:** a plugin lives in `integrations/hermes/`.
