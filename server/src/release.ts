// What the phone's updater reads from the latest release. Pure, so the shape
// is testable without GitHub.

/** Release notes past this many characters are cut; the phone shows a short list. */
export const NOTES_MAX = 4000;

const SHA256 = /^[0-9a-f]{64}$/;

/**
 * SHA256SUMS.txt from `sha256sum`: `<hex>  <name>` per line (`<hex> *<name>`
 * in binary mode). Names map to lowercase hex; anything else is skipped.
 */
export const parseSha256Sums = (text: string): Map<string, string> => {
  const sums = new Map<string, string>();
  for (const raw of text.split(/\r?\n/)) {
    const match = /^([0-9a-fA-F]{64}) [ *](.+)$/.exec(raw.trim());
    if (!match) continue;
    const [, hex, name] = match;
    if (hex && name) sums.set(name.trim(), hex.toLowerCase());
  }
  return sums;
};

export type AndroidUpdate = {
  tag: string;
  version: string;
  notes: string;
  apk: { name: string; size: number; sha256: string | null; url: string };
};

/**
 * `GET /android/update`. [apkUrl] is the site route that redirects to the
 * APK, so the phone never needs a GitHub token. Null when the release holds
 * no APK. `sha256` is null when SHA256SUMS.txt doesn't list it; the phone then
 * refuses to install.
 */
export const androidUpdatePayload = (
  release: { tag: string; body: string; assets: Iterable<{ name: string; size: number }> },
  sums: Map<string, string> | null,
  apkUrl: (name: string) => string,
): AndroidUpdate | null => {
  const apk = [...release.assets].find((a) => a.name.endsWith(".apk"));
  if (!apk) return null;
  const sha256 = sums?.get(apk.name) ?? null;
  return {
    tag: release.tag,
    version: release.tag.replace(/^v/, ""),
    notes: release.body.length > NOTES_MAX ? release.body.slice(0, NOTES_MAX) : release.body,
    apk: {
      name: apk.name,
      size: apk.size,
      sha256: sha256 && SHA256.test(sha256) ? sha256 : null,
      url: apkUrl(apk.name),
    },
  };
};

const DESKTOP_VERSION = /^Desktop version:\s*\*{0,2}v?(\d+\.\d+\.\d+)\*{0,2}\s*$/im;

/** The desktop version a release body names ("Desktop version: **0.1.58**"), or null. */
export const desktopVersionOf = (body: string): string | null => DESKTOP_VERSION.exec(body)?.[1] ?? null;

const BUILD_LINES = ["channel:", "apk build type:", "app version:", "desktop version:", "source commit:"];
const BULLET = /^[*-]\s+/;
const CREDIT = /\s+by @[\w-]+(\s+in\s+\S+)?\s*$/;
const LINK = /\[([^\]]+)]\([^)]*\)/g;

/**
 * A release body as plain lines, the way the phone's ReleaseNotes shows it:
 * the build lines the release job adds and GitHub's headings, links and
 * credits are dropped, and "* Title by @who in https://…" becomes "Title".
 */
export const plainNotes = (body: string, maxLines = 40): string[] =>
  body
    .split(/\r?\n/)
    .map((line) => line.trim())
    .filter((line) => line.length > 0)
    .filter((line) => !BUILD_LINES.some((start) => line.toLowerCase().startsWith(start)))
    .filter((line) => !line.startsWith("#") && !line.startsWith("**Full Changelog**") && !line.startsWith("<!--"))
    .filter((line) => !line.startsWith("**New Contributors**") && !line.includes("made their first contribution"))
    .map((line) =>
      line.replace(BULLET, "").replace(CREDIT, "").replace(LINK, "$1").replaceAll("**", "").replaceAll("`", "").trim(),
    )
    .filter((line) => line.length > 0)
    .slice(0, maxLines);

/** How many pages of releases the desktop notes read, newest first; enough for every version still in use. */
export const NOTES_PAGES = 5;
export const NOTES_PER_PAGE = 100;

/**
 * Desktop version to its notes, from the release list read a page at a time
 * ([fetchPage], from 1) until a short page or [maxPages]. The newest release
 * naming a version wins; drafts are skipped.
 */
export const collectDesktopNotes = async (
  fetchPage: (page: number) => Promise<{ body?: string | null; draft?: boolean }[]>,
  maxPages = NOTES_PAGES,
  perPage = NOTES_PER_PAGE,
): Promise<Map<string, string[]>> => {
  const notes = new Map<string, string[]>();
  for (let page = 1; page <= maxPages; page++) {
    const releases = await fetchPage(page);
    for (const release of releases) {
      const found = release.draft ? null : desktopVersionOf(release.body ?? "");
      if (found && !notes.has(found)) notes.set(found, plainNotes(release.body ?? ""));
    }
    if (releases.length < perPage) break;
  }
  return notes;
};
