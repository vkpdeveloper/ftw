import { afterEach, describe, expect, test } from "bun:test";
import { androidUpdatePayload, NOTES_MAX, parseSha256Sums } from "../src/release.ts";

// The server checks its env when it loads; the routes below need only GITHUB_TOKEN.
process.env.NODE_ENV = "test";
process.env.VERCEL = "1";
process.env.GOOGLE_GENERATIVE_AI_API_KEY ||= "test";
process.env.GROQ_API_KEY ||= "test";
const { env } = await import("../src/lib/index.ts");
const { default: app } = await import("../src/index.ts");

const APK = "CalmOS-v0.0.86-abcdef1-release.apk";
const HEX = "a".repeat(64);
const SUMS = [
  `${HEX}  ${APK}`,
  `${"b".repeat(64)}  latest.yml`,
  `${"C".repeat(64)} *CalmOS-Setup.exe`,
  "not a line",
  "",
].join("\n");

describe("parseSha256Sums", () => {
  test("reads text and binary mode lines, skips the rest", () => {
    const sums = parseSha256Sums(SUMS);
    expect(sums.get(APK)).toBe(HEX);
    expect(sums.get("latest.yml")).toBe("b".repeat(64));
    expect(sums.get("CalmOS-Setup.exe")).toBe("c".repeat(64));
    expect(sums.size).toBe(3);
  });

  test("handles CRLF", () => {
    expect(parseSha256Sums(`${HEX}  ${APK}\r\n`).get(APK)).toBe(HEX);
  });
});

describe("androidUpdatePayload", () => {
  const release = {
    tag: "v0.0.86",
    body: "Notes",
    assets: [
      { name: "latest.yml", size: 10 },
      { name: APK, size: 1234 },
    ],
  };
  const url = (name: string) => `https://example.test/android/update/apk/${name}`;

  test("version is the tag without v, sha256 from the sums", () => {
    expect(androidUpdatePayload(release, parseSha256Sums(SUMS), url)).toEqual({
      tag: "v0.0.86",
      version: "0.0.86",
      notes: "Notes",
      apk: { name: APK, size: 1234, sha256: HEX, url: url(APK) },
    });
  });

  test("no sums leaves sha256 null", () => {
    expect(androidUpdatePayload(release, null, url)?.apk.sha256).toBeNull();
  });

  test("caps the notes", () => {
    const long = androidUpdatePayload({ ...release, body: "x".repeat(NOTES_MAX + 50) }, null, url);
    expect(long?.notes.length).toBe(NOTES_MAX);
  });

  test("no APK, no payload", () => {
    expect(androidUpdatePayload({ ...release, assets: [{ name: "latest.yml", size: 1 }] }, null, url)).toBeNull();
  });
});

describe("routes", () => {
  const realFetch = globalThis.fetch;
  const realToken = env.GITHUB_TOKEN;
  afterEach(() => {
    globalThis.fetch = realFetch;
    env.GITHUB_TOKEN = realToken;
  });

  const githubFake = () => {
    const calls: string[] = [];
    globalThis.fetch = (async (input: string | URL | Request) => {
      const href = String(input instanceof Request ? input.url : input);
      calls.push(href);
      if (href.endsWith("/releases/latest")) {
        return Response.json({
          tag_name: "v0.0.86",
          body: "## What's Changed",
          assets: [
            { url: "https://api.github.test/assets/1", name: APK, size: 1234 },
            { url: "https://api.github.test/assets/2", name: "SHA256SUMS.txt", size: 300 },
          ],
        });
      }
      if (href.endsWith("/assets/2")) return new Response(SUMS);
      if (href.endsWith("/assets/1")) {
        return new Response(null, { status: 302, headers: { location: "https://signed.github.test/apk" } });
      }
      return new Response("nope", { status: 404 });
    }) as typeof fetch;
    return calls;
  };

  test("GET /android/update returns the latest version with the APK's hash", async () => {
    env.GITHUB_TOKEN = "test";
    githubFake();
    const res = await app.request("/android/update");
    expect(res.status).toBe(200);
    expect(res.headers.get("cache-control")).toBe("no-store");
    const body = (await res.json()) as Record<string, any>;
    expect(body.version).toBe("0.0.86");
    expect(body.notes).toBe("## What's Changed");
    expect(body.apk.sha256).toBe(HEX);
    expect(body.apk.url).toBe(`https://ftw.ordinity.com/android/update/apk/${APK}`);
  });

  test("the APK route redirects to the signed asset, and only for the APK", async () => {
    env.GITHUB_TOKEN = "test";
    githubFake();
    const res = await app.request(`/android/update/apk/${APK}`);
    expect(res.status).toBe(302);
    expect(res.headers.get("location")).toBe("https://signed.github.test/apk");
    expect((await app.request("/android/update/apk/SHA256SUMS.txt")).status).toBe(404);
  });

  test("without a token there are no updates", async () => {
    env.GITHUB_TOKEN = undefined;
    expect((await app.request("/android/update")).status).toBe(503);
  });
});
