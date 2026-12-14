// The rules behind computer time (activity.ts), apart from Electron so they can be tested.

export interface FrontApp {
  name: string
  pid: number
}

/** With no input for this long the app in front rarely changes: it is read again only every IDLE_SAMPLE_MS. */
export const IDLE_BACKOFF_S = 20
export const IDLE_SAMPLE_MS = 30_000

/** The name and pid in `lsappinfo info -only name -only pid` output, or null. */
export function parseLsappinfo(info: string): FrontApp | null {
  const name = info.match(/^"(.+?)" ASN/m)?.[1] ?? info.match(/"LSDisplayName"="(.+?)"/)?.[1]
  const pid = Number(info.match(/pid = (\d+)/)?.[1] ?? info.match(/"pid"=(\d+)/)?.[1])
  return name && pid ? { name, pid } : null
}

/**
 * Whether a sample reads the app in front again, or counts the time to the
 * app read last: someone at the keys gets a fresh read every sample, an idle
 * computer only every IDLE_SAMPLE_MS.
 */
export function freshSampleDue(idleS: number, sinceFreshMs: number, havePrevious: boolean): boolean {
  return !havePrevious || idleS < IDLE_BACKOFF_S || sinceFreshMs >= IDLE_SAMPLE_MS
}
