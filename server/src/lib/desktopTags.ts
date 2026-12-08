/** The highest desktop-vX.Y.Z among git refs like refs/tags/desktop-v0.1.10, or null. Android releases use plain vX.Y.Z tags. */
export const latestDesktopTag = (refs: string[]): string | null => {
  let best: { tag: string; rank: number } | null = null;
  for (const ref of refs) {
    const tag = ref.replace(/^refs\/tags\//, "");
    const match = /^desktop-v(\d+)\.(\d+)\.(\d+)$/.exec(tag);
    if (!match) continue;
    const [major, minor, patch] = match.slice(1).map(Number);
    const rank = (major ?? 0) * 1e12 + (minor ?? 0) * 1e6 + (patch ?? 0);
    if (!best || rank > best.rank) best = { tag, rank };
  }
  return best?.tag ?? null;
};
