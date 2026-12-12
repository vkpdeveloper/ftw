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
