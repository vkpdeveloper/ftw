import { describe, expect, test } from "bun:test";
import { latestDesktopTag } from "../src/lib/desktopTags.ts";

describe("latestDesktopTag", () => {
  test("compares versions as numbers, not strings", () => {
    const refs = ["refs/tags/desktop-v0.1.9", "refs/tags/desktop-v0.1.10", "refs/tags/desktop-v0.1.2"];
    expect(latestDesktopTag(refs)).toBe("desktop-v0.1.10");
  });

  test("ignores Android tags and anything that is not a plain version", () => {
    const refs = ["refs/tags/v9.9.9", "refs/tags/desktop-v2.0.0-beta", "refs/tags/desktop-v1.0.0"];
    expect(latestDesktopTag(refs)).toBe("desktop-v1.0.0");
  });

  test("returns null before the first desktop release", () => {
    expect(latestDesktopTag(["refs/tags/v0.0.45"])).toBeNull();
  });
});
