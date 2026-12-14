// Tailscale's LocalAPI: the same status `tailscale status --json` prints,
// asked of tailscaled directly, so reading the tailnet no longer starts a
// process. tailscaled listens on a Unix socket (Linux, and the open-source
// tailscaled on macOS) or a named pipe (Windows); the Mac apps listen on a
// localhost port with a token instead, which the standalone app keeps in
// /Library/Tailscale and the App Store app in its sandbox, found the way
// Tailscale's own CLI finds it (lsof on the IPNExtension, once). Where none
// answers, discovery.ts falls back to the CLI, less often.
import { execFile } from 'node:child_process'
import { existsSync, readFileSync, readlinkSync } from 'node:fs'
import { request } from 'node:http'

export type LocalApi = { socketPath: string } | { port: number; token: string }

const STATUS_PATH = '/localapi/v0/status'
/** The Host Tailscale's own client sends; tailscaled checks it. */
const API_HOST = 'local-tailscaled.sock'
const TIMEOUT_MS = 3000
const MAX_BYTES = 4 * 1024 * 1024
const MACSYS_DIR = '/Library/Tailscale'
const MAC_APP = '/Applications/Tailscale.app'

/** Where tailscaled's own socket or pipe may be, tried in order. */
export function socketPaths(platform: NodeJS.Platform = process.platform): string[] {
  if (platform === 'darwin') return ['/var/run/tailscaled.socket']
  if (platform === 'win32') return ['\\\\.\\pipe\\ProtectedPrefix\\Administrators\\Tailscale\\tailscaled']
  return ['/var/run/tailscale/tailscaled.sock', '/run/tailscale/tailscaled.sock']
}

/**
 * The standalone Mac app: `ipnport` is a link whose target is the port, and
 * `sameuserproof-<port>` holds the token. Null when either is missing or odd.
 */
export function macsysEndpoint(read: { link(path: string): string; file(path: string): string }, dir = MACSYS_DIR): LocalApi | null {
  try {
    const portText = read.link(`${dir}/ipnport`).trim()
    const port = Number(portText)
    if (!/^\d{1,5}$/.test(portText) || port < 1 || port > 65535) return null
    const token = read.file(`${dir}/sameuserproof-${portText}`).trim()
    return /^[\w-]{1,128}$/.test(token) ? { port, token } : null
  } catch {
    return null
  }
}

/**
 * The App Store app, from `lsof -n -a -u<uid> -c IPNExtension -F`: the file it
 * holds open, `.../<group>.io.tailscale.ipn.macos/sameuserproof-<port>-<token>`.
 */
export function lsofEndpoint(output: string): LocalApi | null {
  const marker = '.tailscale.ipn.macos/sameuserproof-'
  for (const line of output.split('\n')) {
    const at = line.indexOf(marker)
    if (at < 0) continue
    const match = /^(\d{1,5})-([\w-]{1,128})$/.exec(line.slice(at + marker.length).trim())
    if (!match) continue
    const port = Number(match[1])
    if (port >= 1 && port <= 65535) return { port, token: match[2] }
  }
  return null
}

/** The request for [api]: the Host and header Tailscale's client sends, and the token as a password. */
export function statusRequest(api: LocalApi): { socketPath?: string; host?: string; port?: number; path: string; headers: Record<string, string> } {
  const headers: Record<string, string> = { Host: API_HOST, 'Sec-Tailscale': 'localapi' }
  if ('socketPath' in api) return { socketPath: api.socketPath, path: STATUS_PATH, headers }
  headers.Authorization = `Basic ${Buffer.from(`:${api.token}`).toString('base64')}`
  return { host: '127.0.0.1', port: api.port, path: STATUS_PATH, headers }
}

/** The status JSON from [api], or null when it does not answer with one. */
export function askStatus(api: LocalApi): Promise<string | null> {
  return new Promise((resolve) => {
    let done = false
    const finish = (value: string | null) => {
      if (done) return
      done = true
      resolve(value)
    }
    const req = request({ ...statusRequest(api), method: 'GET', timeout: TIMEOUT_MS }, (res) => {
      if (res.statusCode !== 200) {
        res.resume()
        return finish(null)
      }
      const chunks: Buffer[] = []
      let size = 0
      res.on('data', (chunk: Buffer) => {
        size += chunk.length
        if (size > MAX_BYTES) {
          req.destroy()
          return finish(null)
        }
        chunks.push(chunk)
      })
      res.on('end', () => finish(Buffer.concat(chunks).toString('utf8')))
      res.on('error', () => finish(null))
    })
    req.on('timeout', () => {
      req.destroy()
      finish(null)
    })
    req.on('error', () => finish(null))
    req.end()
  })
}

function lsofApi(): Promise<LocalApi | null> {
  const uid = process.getuid?.()
  if (uid === undefined) return Promise.resolve(null)
  return new Promise((resolve) => {
    execFile('/usr/sbin/lsof', ['-n', '-a', `-u${uid}`, '-c', 'IPNExtension', '-F'], { timeout: 5000, maxBuffer: 4 * 1024 * 1024 }, (_error, stdout) =>
      resolve(lsofEndpoint(String(stdout ?? ''))),
    )
  })
}

/**
 * Every LocalAPI endpoint worth trying here, cheapest first; the App Store
 * app's needs one lsof, skipped only when the standalone app's files lead to
 * an endpoint that answers ([answers]): they stay behind when it is removed.
 */
export async function findApis(
  platform: NodeJS.Platform = process.platform,
  answers: (api: LocalApi) => Promise<boolean> = async (api) => (await askStatus(api)) !== null,
): Promise<LocalApi[]> {
  // Windows pipes are not files existsSync can see: tried as they are.
  const found: LocalApi[] = socketPaths(platform)
    .filter((path) => platform === 'win32' || existsSync(path))
    .map((socketPath) => ({ socketPath }))
  if (platform !== 'darwin') return found
  const macsys = macsysEndpoint({ link: (path) => readlinkSync(path), file: (path) => readFileSync(path, 'utf8') })
  if (macsys) found.push(macsys)
  if ((!macsys || !(await answers(macsys))) && existsSync(MAC_APP)) {
    const store = await lsofApi()
    if (store) found.push(store)
  }
  return found
}
