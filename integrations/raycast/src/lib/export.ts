import { writeFile } from "node:fs/promises";
import { randomUUID } from "node:crypto";
import { join } from "node:path";
import { homedir } from "node:os";
import { EuraikaNotetakerError } from "./errors";

export async function saveMarkdown(
  title: string,
  markdown: string,
  directory = join(homedir(), "Downloads"),
): Promise<string> {
  const filename =
    (title
      .replace(/[^\p{L}\p{N} _-]/gu, "")
      .trim()
      .slice(0, 80) || "Meeting") + `-${randomUUID()}.md`;
  const path = join(directory, filename);
  try {
    await writeFile(path, markdown, { flag: "wx", mode: 0o600 });
  } catch {
    throw new EuraikaNotetakerError(
      "The Markdown file could not be saved. You can check access to your Downloads folder.",
    );
  }
  return path;
}
