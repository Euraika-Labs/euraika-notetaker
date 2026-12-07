import { accessSync, constants, existsSync, readFileSync } from "node:fs";
import nodePath from "node:path";

// New profiles use Euraika-Notetaker; before the app renames it, an existing Euraika-Notetaker profile is still found.
function preferredProfile(path, base) {
  const current = path.join(base, "Euraika-Notetaker");
  const legacy = path.join(base, "Yogurt");
  return existsSync(current) || !existsSync(legacy) ? current : legacy;
}

export function profileFolder(platform, env, home) {
  const path = platform === "win32" ? nodePath.win32 : nodePath.posix;
  if (env.EURAIKA_NOTETAKER_USER_DATA) return env.EURAIKA_NOTETAKER_USER_DATA;
  if (platform === "darwin")
    return preferredProfile(path, path.join(home, "Library", "Application Support"));
  if (platform === "win32")
    return env.APPDATA ? preferredProfile(path, env.APPDATA) : undefined;
  return preferredProfile(path, env.XDG_CONFIG_HOME || path.join(home, ".config"));
}

// Every place the installed helper can be, most likely first.
export function helperPlaces(platform, env, home, read = readText) {
  const path = platform === "win32" ? nodePath.win32 : nodePath.posix;
  const profile = profileFolder(platform, env, home);
  // An installation from before the rename has the helper under its old name.
  const helpers = ["euraika-notetaker-mcp", "yogurt-mcp"];
  if (platform === "darwin") {
    return ["Euraika-Notetaker.app", "Yogurt.app"].flatMap((app) =>
      helpers.flatMap((helper) => {
        const inside = [app, "Contents", "Resources", "bin", helper];
        return [
          path.join("/Applications", ...inside),
          path.join(home, "Applications", ...inside),
        ];
      }),
    );
  }
  if (platform === "win32") {
    const inside = (helper) => ["resources", "bin", `${helper}.exe`];
    // Euraika-Notetaker writes where it was installed each time it opens, which covers a folder the person chose.
    const exe = profile && read(path.join(profile, "mcp-launch"))?.trim();
    return [
      ...(exe
        ? helpers.map((helper) => path.join(path.dirname(exe), ...inside(helper)))
        : []),
      ...["Euraika-Notetaker", "Yogurt"].flatMap((app) =>
        env.LOCALAPPDATA
          ? helpers.map((helper) =>
              path.join(env.LOCALAPPDATA, "Programs", app, ...inside(helper)),
            )
          : [],
      ),
    ];
  }
  // Linux: the AppImage mounts somewhere new each time, so Euraika-Notetaker keeps a copy of the helper in its profile folder.
  return helpers.map((helper) => path.join(profile, "bin", helper));
}

// EURAIKA_NOTETAKER_MCP_HELPER, when set, is the only place looked at.
export function findHelper({
  platform = process.platform,
  env = process.env,
  home = env.HOME || env.USERPROFILE || "",
  runs = canRun,
  read = readText,
} = {}) {
  const places = env.EURAIKA_NOTETAKER_MCP_HELPER
    ? [env.EURAIKA_NOTETAKER_MCP_HELPER]
    : helperPlaces(platform, env, home, read);
  return places.find(runs);
}

function canRun(file) {
  try {
    accessSync(file, constants.X_OK);
    return true;
  } catch {
    return false;
  }
}

function readText(file) {
  try {
    return readFileSync(file, "utf8");
  } catch {
    return undefined;
  }
}
