# euraika-notetaker-mcp

One command that starts the MCP server of [Euraika-Notetaker](https://www.euraika-labs.net), the free meeting notes app that runs on your own computer. With it, an AI app such as Claude, Cursor or Hermes can search and read your meetings, notes and transcripts.

```json
{
  "mcpServers": {
    "euraika-notetaker": {
      "command": "npx",
      "args": ["-y", "euraika-notetaker-mcp"]
    }
  }
}
```

## What you need

- Euraika-Notetaker installed and opened once, on Mac, Windows or Linux. [Download it here](https://www.euraika-labs.net).
- In Euraika-Notetaker, **Settings → AI apps → Let AI apps read your meetings** turned on. It is off until you turn it on. Changing meetings is a second switch, also off.
- Node.js 18 or newer.

## What it does

The MCP server is inside Euraika-Notetaker. The app ships a small helper, `euraika-notetaker-mcp`, that passes messages between an AI app and Euraika-Notetaker, and opens it in the background when it's closed. This package finds that helper and starts it, with input and output handed straight through. It is the same as pasting the helper's path from the app's Settings into your AI app, without the path.

It looks here:

| Computer | Place |
| --- | --- |
| Mac | `/Applications/Euraika-Notetaker.app`, then `~/Applications/Euraika-Notetaker.app`, with legacy Yogurt locations as fallback |
| Windows | where Euraika-Notetaker was installed (it notes this in `%APPDATA%\Euraika-Notetaker`, or `%APPDATA%\Yogurt` until migration), then `%LOCALAPPDATA%\Programs\Euraika-Notetaker`, with legacy Yogurt locations as fallback |
| Linux | `~/.config/Euraika-Notetaker/bin/euraika-notetaker-mcp`, with `~/.config/Yogurt/bin/` (either helper name) used until the app renames an existing profile |

Set `EURAIKA_NOTETAKER_MCP_HELPER` to the helper's full path to use another copy.

## Without Euraika-Notetaker

The server still starts and lists Euraika-Notetaker's tools, so an AI app or a directory can see what it offers. Every tool call answers that Euraika-Notetaker needs to be installed, with the download link. Install Euraika-Notetaker, then restart your AI app.

## Privacy

This package makes no network calls, sends no telemetry and writes nothing to disk. Your meetings stay in Euraika-Notetaker. An AI app you connect may send what it reads to its own online model.

## Development

```sh
npm test         # no dependencies to install
npm run tools    # writes tools.json again from the app's tool definitions (needs the repo's pnpm install)
```

`tools.json` is the tool list given when Euraika-Notetaker isn't installed. A test in the app (`app/test/mcpLauncherTools.test.ts`) fails when it no longer matches the app.

MIT license.
