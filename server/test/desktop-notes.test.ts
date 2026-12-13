import { afterEach, describe, expect, test } from "bun:test";
import { collectDesktopNotes, desktopVersionOf, plainNotes } from "../src/release.ts";

const BODY = [
  "Channel: **stable**",
  "",
  "APK build type: **release**",
  "",
  "App version: **0.0.90**",
  "",
  "Desktop version: **0.1.58**",
  "",
  "Source commit: `abc123`",
  "## What's Changed",
  "* Say when an update is ready by @vkpdeveloper in https://github.com/vkpdeveloper/ftw/pull/210",
  "- Show **battery** moments in [Settings](https://example.invalid)",
  "**Full Changelog**: https://github.com/vkpdeveloper/ftw/compare/v0.0.89...v0.0.90",
].join("\n");

describe("desktopVersionOf", () => {
  test("reads the desktop version the release job writes", () => {
    expect(desktopVersionOf(BODY)).toBe("0.1.58");
  });
  test("null when the body names none", () => {
    expect(desktopVersionOf("Channel: **stable**")).toBeNull();
    expect(desktopVersionOf("")).toBeNull();
  });
});

describe("plainNotes", () => {
  test("keeps only the changes, without build lines, credits or links", () => {
    expect(plainNotes(BODY)).toEqual(["Say when an update is ready", "Show battery moments in Settings"]);
  });
  test("stops at maxLines", () => {
    expect(plainNotes("* a\n* b\n* c", 2)).toEqual(["a", "b"]);
  });
});

describe("collectDesktopNotes", () => {
  const release = (version: string, draft = false) => ({ draft, body: `Desktop version: **${version}**\n* Notes for ${version}` });

  test("reads further pages until a short one, newest release first", async () => {
    const pages: Record<number, ReturnType<typeof release>[]> = {
      1: [release("0.1.60", true), release("0.1.59"), release("0.1.58")],
      2: [release("0.1.57"), release("0.1.58")],
      3: [release("0.1.50")],
    };
    const asked: number[] = [];
    const notes = await collectDesktopNotes(async (page) => {
      asked.push(page);
      return pages[page] ?? [];
    }, 5, 3);
    expect(asked).toEqual([1, 2]);
    expect(notes.get("0.1.57")).toEqual(["Notes for 0.1.57"]);
    expect(notes.get("0.1.58")).toEqual(["Notes for 0.1.58"]);
    expect(notes.has("0.1.60")).toBe(false);
    expect(notes.has("0.1.50")).toBe(false);
  });

  test("stops at maxPages", async () => {
    const asked: number[] = [];
    await collectDesktopNotes(async (page) => {
      asked.push(page);
      return [release(`0.1.${page}`)];
    }, 3, 1);
    expect(asked).toEqual([1, 2, 3]);
  });
});

describe("GET /desktop/notes/:version", () => {
  process.env.NODE_ENV = "test";
  process.env.VERCEL = "1";
  process.env.GOOGLE_GENERATIVE_AI_API_KEY ||= "test";
  process.env.GROQ_API_KEY ||= "test";
  const realFetch = globalThis.fetch;
  afterEach(() => {
    globalThis.fetch = realFetch;
  });

  test("shows the notes of the release that carries the version, reading GitHub once", async () => {
    const { env } = await import("../src/lib/index.ts");
    const { default: app } = await import("../src/index.ts");
    const realToken = env.GITHUB_TOKEN;
    env.GITHUB_TOKEN = "test";
    const calls: string[] = [];
    globalThis.fetch = (async (input: string | URL | Request) => {
      calls.push(String(input instanceof Request ? input.url : input));
      return Response.json([
        { draft: true, body: "Desktop version: **0.1.59**\n* Not out yet" },
        { draft: false, body: `${BODY}\n* Fix <b>tags</b>` },
      ]);
    }) as typeof fetch;
    try {
      const res = await app.request("/desktop/notes/0.1.58");
      expect(res.status).toBe(200);
      const html = await res.text();
      expect(html).toContain("What's new in CalmOS 0.1.58");
      expect(html).toContain("<li>Say when an update is ready</li>");
      expect(html).toContain("Fix &lt;b&gt;tags&lt;/b&gt;");
      expect((await app.request("/desktop/notes/0.1.59")).status).toBe(404);
      expect(calls.length).toBe(1);
      expect((await app.request("/desktop/notes/latest")).status).toBe(404);
    } finally {
      env.GITHUB_TOKEN = realToken;
    }
  });
});
