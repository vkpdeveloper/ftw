import { resolve } from 'node:path'
import { fileURLToPath } from 'node:url'

/**
 * Whether [url] is this app's own renderer page: the dev server's origin
 * while developing ([devUrl] set), otherwise the bundled [rendererFile]
 * (query and hash aside, since every window loads the same page).
 */
export function isOwnPage(url: string, devUrl: string | undefined, rendererFile: string, platform: string = process.platform): boolean {
  let page: URL
  try {
    page = new URL(url)
  } catch {
    return false
  }
  if (devUrl) {
    try {
      return page.origin === new URL(devUrl).origin
    } catch {
      return false
    }
  }
  if (page.protocol !== 'file:') return false
  let path: string
  try {
    path = resolve(fileURLToPath(page))
  } catch {
    return false
  }
  const own = resolve(rendererFile)
  return platform === 'win32' ? path.toLowerCase() === own.toLowerCase() : path === own
}
