import assert from "node:assert/strict";
import { test, after } from "node:test";
import { mkdtempSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { fileURLToPath } from "node:url";
import { importMeetings } from "../src/sync.ts";
import { connect, problems } from "../src/notetaker.ts";
import { findHelper } from "../src/find.ts";

process.env.TZ = "UTC";
const fake = fileURLToPath(new URL("fake-notetaker.mjs", import.meta.url));
const dir = mkdtempSync(join(tmpdir(), "euraika-notetaker-obsidian-"));
after(() => rmSync(dir, { recursive: true, force: true }));

// Made-up meetings only.
const transcript = "\n\n## Transcript\n\n**Priya Nair** (0:04)\n\nLet us move the launch to March.\n";
type Fake = {
  id: string;
  title: string;
  start: string;
  attendees: Array<{ name: string; email: null }>;
  folders: Array<{ id: string; name: string }>;
  exported: string;
  summary: string | null;
};
let meetings: Fake[] = [
  {
    id: "m-budget",
    title: "Budget review: Q3/Q4",
    start: "2026-11-03T15:00:00.000Z",
    attendees: [{ name: "Priya Nair", email: null }, { name: "Dana Lund", email: null }],
    folders: [{ id: "f-1", name: "Planning" }],
    exported: `# Budget review: Q3/Q4\n\nNovember 3, 2026\n\n## Decisions\n\n- Launch moves to March.${transcript}`,
    summary: "## Decisions\n\n- Launch moves to March.",
  },
  ...[16, 18].map((hour) => ({
    id: `m-sync-${hour}`,
    title: "Weekly sync",
    start: `2026-11-10T${hour}:00:00.000Z`,
    attendees: [],
    folders: [],
    exported: `# Weekly sync\n\nNovember 10, 2026\n\nNothing new.\n`,
    summary: null,
  })),
];
let n = 0;
function euraikaNotetakerWith(env: Record<string, string> = {}) {
  const file = join(dir, `meetings-${n++}.json`);
  writeFileSync(file, JSON.stringify(meetings));
  return connect(process.execPath, [fake], { ...process.env, FAKE_MEETINGS: file, FAKE_LOG: log, ...env });
}
const log = join(dir, "tools.log");

/** An Obsidian vault in memory: what the plugin reads from Obsidian's own metadata (each note's euraika-notetaker-id) and its files. */
function memoryVault() {
  const files = new Map<string, string>();
  const writes: string[] = [];
  // notes Obsidian hasn't indexed yet: its first start in a vault, or after its cache is rebuilt
  const unindexed = new Set<string>();
  const idOf = (text: string) => /^---\n[\s\S]*?^euraika-notetaker-id: (.+)$[\s\S]*?^---$/m.exec(text)?.[1];
  return {
    files,
    writes,
    unindexed,
    notes: () => [...files].map(([path, text]) => (unindexed.has(path) ? { path, unread: true } : { path, id: idOf(text) })),
    read: async (path: string) => files.get(path)!,
    write: async (path: string, text: string) => void (writes.push(path), files.set(path, text)),
    create: async (path: string, text: string) => void (writes.push(path), files.set(path, text)),
  };
}

async function run(vault: ReturnType<typeof memoryVault>, includeTranscript = false) {
  const notetaker = await euraikaNotetakerWith();
  try {
    return await importMeetings(notetaker, vault, { folder: "Euraika-Notetaker", includeTranscript });
  } finally {
    notetaker.close();
  }
}

test("the first import makes a note per meeting, with Euraika-Notetaker's properties and no transcript", async () => {
  const vault = memoryVault();
  vault.files.set("Euraika-Notetaker/Weekly sync 2026-11-10.md", "Someone else's note");
  assert.deepEqual(await run(vault), { created: 3, updated: 0 });
  assert.deepEqual([...vault.files.keys()].sort(), [
    "Euraika-Notetaker/Budget review Q3 Q4 2026-11-03.md",
    "Euraika-Notetaker/Weekly sync 2026-11-10 (2).md",
    "Euraika-Notetaker/Weekly sync 2026-11-10 (3).md",
    "Euraika-Notetaker/Weekly sync 2026-11-10.md",
  ]);
  assert.equal(vault.files.get("Euraika-Notetaker/Weekly sync 2026-11-10.md"), "Someone else's note");
  assert.equal(
    vault.files.get("Euraika-Notetaker/Budget review Q3 Q4 2026-11-03.md"),
    "---\neuraika-notetaker-id: m-budget\ndate: 2026-11-03T15:00\nattendees:\n  - Priya Nair\n  - Dana Lund\nfolders:\n  - Planning\n---\n\nNovember 3, 2026\n\n## Decisions\n\n- Launch moves to March.\n",
  );
});

test("importing again writes nothing when nothing changed", async () => {
  const vault = memoryVault();
  await run(vault);
  vault.writes.length = 0;
  assert.deepEqual(await run(vault), { created: 0, updated: 0 });
  assert.deepEqual(vault.writes, []);
});

test("a renamed, moved note with the person's own properties is updated in place, keeping them", async () => {
  const vault = memoryVault();
  await run(vault);
  const old = vault.files.get("Euraika-Notetaker/Budget review Q3 Q4 2026-11-03.md")!;
  vault.files.delete("Euraika-Notetaker/Budget review Q3 Q4 2026-11-03.md");
  const mine = old.replace("---\neuraika-notetaker-id", "---\nproject: \"[[Launch]]\"\neuraika-notetaker-id");
  vault.files.set("Projects/Launch budget.md", mine);

  meetings = meetings.map((m) =>
    m.id === "m-budget" ? { ...m, folders: [...m.folders, { id: "f-2", name: "Finance" }], exported: m.exported.replace("March", "April") } : m,
  );
  vault.writes.length = 0;
  assert.deepEqual(await run(vault, true), { created: 0, updated: 1 });
  assert.deepEqual(vault.writes, ["Projects/Launch budget.md"]);
  const now = vault.files.get("Projects/Launch budget.md")!;
  assert.match(now, /^---\nproject: "\[\[Launch\]\]"\neuraika-notetaker-id: m-budget\n/);
  assert.match(now, /folders:\n  - Planning\n  - Finance\n---/);
  assert.match(now, /Launch moves to April\.\n\n## Transcript\n\n\*\*Priya Nair\*\* \(0:04\)/);
  assert.ok(![...vault.files.keys()].some((p) => p.startsWith("Euraika-Notetaker/Budget")));
});

test("notes Obsidian hasn't indexed yet are read, so they aren't imported twice", async () => {
  const vault = memoryVault();
  await run(vault);
  for (const path of vault.files.keys()) vault.unindexed.add(path);
  vault.writes.length = 0;
  assert.deepEqual(await run(vault), { created: 0, updated: 0 });
  assert.deepEqual(vault.writes, []);
});

test("it only ever reads from Euraika-Notetaker", () => {
  const called = new Set(readFileSync(log, "utf8").trim().split("\n"));
  assert.deepEqual([...called].sort(), ["export_meeting", "list_meetings"]);
});

test("AI apps access off: says where to turn it on", async () => {
  const notetaker = await euraikaNotetakerWith({ FAKE_SCENARIO: "access-off" });
  try {
    await assert.rejects(importMeetings(notetaker, memoryVault(), { folder: "Euraika-Notetaker", includeTranscript: false }), {
      message: problems.access,
    });
  } finally {
    notetaker.close();
  }
  assert.match(problems.access, /Settings › Connections/);
  assert.match(problems.access, /Let AI apps read your meetings/);
});

test("Euraika-Notetaker closed: says to open it", async () => {
  await assert.rejects(euraikaNotetakerWith({ FAKE_SCENARIO: "closed" }), { message: problems.closed });
});

test("no Euraika-Notetaker on this computer: the helper isn't found, and the plugin says to install it", async () => {
  assert.equal(findHelper({ platform: "darwin", env: {}, home: "/Users/sam", runs: () => false }), undefined);
  assert.equal(
    findHelper({ platform: "darwin", env: {}, home: "/Users/sam", runs: (f) => f.startsWith("/Users/sam") }),
    "/Users/sam/Applications/Euraika-Notetaker.app/Contents/Resources/bin/euraika-notetaker-mcp",
  );
  assert.equal(
    findHelper({ platform: "linux", env: { XDG_CONFIG_HOME: "/c" }, home: "/home/sam", runs: () => true }),
    "/c/Euraika-Notetaker/bin/euraika-notetaker-mcp",
  );
  await assert.rejects(connect(join(dir, "no-such-helper")), { message: problems.missing });
});

test("a long history is read a page at a time, all of it", async () => {
  meetings = Array.from({ length: 230 }, (_, i) => ({
    id: `m-${i}`,
    title: `Standup ${i}`,
    start: new Date(Date.UTC(2026, 0, 1) + i * 3_600_000).toISOString(),
    attendees: [],
    folders: [],
    exported: `# Standup ${i}\n`,
    summary: null,
  }));
  assert.deepEqual(await run(memoryVault()), { created: 230, updated: 0 });
});

test("works with the browser's timers, which Obsidian's window has (numbers, no unref)", async () => {
  const real = globalThis.setTimeout;
  const browserLike = (f: () => void, ms?: number) => Number(real(f, ms));
  globalThis.setTimeout = browserLike as unknown as typeof setTimeout;
  try {
    await assert.rejects(euraikaNotetakerWith({ FAKE_SCENARIO: "closed" }), { message: problems.closed });
    const notetaker = await euraikaNotetakerWith();
    notetaker.close();
  } finally {
    globalThis.setTimeout = real;
  }
});
