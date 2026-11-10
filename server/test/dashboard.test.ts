import { describe, expect, test } from "bun:test";
import type { Stats } from "../src/dashboard/stats.ts";

// The server checks its env when it loads; the page itself needs none of these.
process.env.NODE_ENV = "test";
process.env.GOOGLE_GENERATIVE_AI_API_KEY ||= "test";
process.env.GROQ_API_KEY ||= "test";
const { dashboardPage } = await import("../src/dashboard/view.ts");

const failed = { ok: false } as const;

const stats = (companion: Stats["companion"]): Stats => ({
  loadedAt: Date.UTC(2026, 10, 11, 9),
  range: 7,
  overview: failed,
  retention: failed,
  engagement: failed,
  enabled: failed,
  usage: failed,
  discovery: failed,
  ai: failed,
  advanced: failed,
  helps: failed,
  companion,
});

describe("companion section", () => {
  test("shows the paired share, desktop features, phone requests and OS split", () => {
    const html = dashboardPage(
      stats({
        ok: true,
        data: {
          snapshots: 40,
          withComputer: 10,
          days: ["2026-11-10", "2026-11-11"],
          dau: [3, 4],
          people: 5,
          features: [{ feature: "screen_mirror", uses: 9, people: 2 }],
          phoneAsks: [{ feature: "photos", installs: 3 }],
          os: [
            { os: "macos", people: 4 },
            { os: "linux", people: 1 },
          ],
        },
      }),
    );
    expect(html).toContain('id="companion"');
    expect(html).toContain("25%");
    expect(html).toContain("Screen mirror");
    expect(html).toContain("Photos");
    expect(html).toContain("macOS");
    expect(html).not.toContain("—");
  });

  test("a failed query keeps the rest of the page", () => {
    const html = dashboardPage(stats(failed));
    expect(html).toContain('id="companion"');
    expect(html).toContain("Could not load");
  });
});
