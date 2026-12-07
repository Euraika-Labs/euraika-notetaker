import { access } from "node:fs/promises";
import { constants } from "node:fs";
import { Client } from "@modelcontextprotocol/sdk/client/index.js";
import {
  StdioClientTransport,
  type StdioServerParameters,
} from "@modelcontextprotocol/sdk/client/stdio.js";
import { refusal, states, EuraikaNotetakerError } from "./errors";

export const helperPath =
  "/Applications/Euraika-Notetaker.app/Contents/Resources/bin/euraika-notetaker-mcp";
// an installation from before the rename, with either helper name
const legacyHelperPaths = [
  "/Applications/Yogurt.app/Contents/Resources/bin/euraika-notetaker-mcp",
  "/Applications/Yogurt.app/Contents/Resources/bin/yogurt-mcp",
];
export type Call = (
  name: string,
  args?: Record<string, unknown>,
  signal?: AbortSignal,
) => Promise<string>;

type Options = { server: StdioServerParameters; timeout?: number };

// Each operation owns its helper so navigation, errors, and timeouts cannot leave a relay behind.
export function createCaller(options?: Options): Call {
  return async (name, args = {}, signal) => {
    let command = options?.server.command ?? helperPath;
    if (!options) {
      if (process.env.NODE_ENV === "test")
        throw new Error("Tests must provide a stub MCP server.");
      try {
        await access(command, constants.X_OK);
      } catch {
        for (const legacy of legacyHelperPaths) {
          try {
            await access(legacy, constants.X_OK);
            command = legacy;
            break;
          } catch {
            // not this one
          }
        }
        if (command === helperPath)
          throw new EuraikaNotetakerError(states.missing);
      }
    }
    signal?.throwIfAborted();
    const server = options?.server ?? { command };
    const transport = new StdioClientTransport({
      ...server,
      env: { ...server.env, EURAIKA_NOTETAKER_MCP_NO_LAUNCH: "1" },
      stderr: "pipe",
    });
    let stderr = "";
    transport.stderr?.on("data", (chunk: Buffer) => {
      stderr = (stderr + chunk.toString()).slice(-4096);
    });
    const client = new Client({ name: "euraika-notetaker-raycast", version: "1.0.0" });
    try {
      await client.connect(transport, {
        timeout: options?.timeout ?? 10000,
        signal,
      });
      const result = await client.callTool(
        { name, arguments: args },
        undefined,
        {
          timeout: options?.timeout ?? (name === "ask" ? 180000 : 20000),
          signal,
        },
      );
      if (
        !Array.isArray(result.content) ||
        result.content.some(
          (part) => part.type !== "text" || typeof part.text !== "string",
        )
      ) {
        throw new EuraikaNotetakerError(states.invalid);
      }
      const text = result.content.map((part) => part.text).join("\n");
      if (result.isError) throw refusal(text);
      return text;
    } catch (error) {
      if (error instanceof EuraikaNotetakerError || signal?.aborted) throw error;
      if (/isn't running|is closed/i.test(stderr))
        throw new EuraikaNotetakerError(states.closed);
      if (error instanceof Error && /timed out|timeout/i.test(error.message))
        throw new EuraikaNotetakerError(states.timeout);
      throw new EuraikaNotetakerError(states.connection);
    } finally {
      await client.close().catch(() => undefined);
      await transport.close().catch(() => undefined);
    }
  };
}

export const callEuraikaNotetaker = createCaller();
