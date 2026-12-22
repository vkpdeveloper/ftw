// calmfile:// URLs: how windows show a phone photo or file at full size. The
// main process fetches the item into its cache and serves it, so <img>, PDF
// frames and <video> can load it like any page resource. Videos from Photos
// are served in ranges straight from the phone, so they play while they stream.
import type { PhoneItem } from './bridge'

export const ITEM_SCHEME = 'calmfile'

export function itemUrl(item: PhoneItem): string {
  const params =
    item.kind !== 'file'
      ? new URLSearchParams({ [item.kind]: item.id, name: item.name })
      : new URLSearchParams({ path: item.path, name: item.name, size: String(item.size), modified: String(item.modified) })
  return `${ITEM_SCHEME}://item/?${params}`
}

export function itemFromUrl(url: string): PhoneItem | null {
  let parsed: URL
  try {
    parsed = new URL(url)
  } catch {
    return null
  }
  if (parsed.protocol !== `${ITEM_SCHEME}:`) return null
  const params = parsed.searchParams
  const name = params.get('name') ?? ''
  const photo = params.get('photo')
  if (photo) return { kind: 'photo', id: photo, name }
  const video = params.get('video')
  if (video) return { kind: 'video', id: video, name }
  const path = params.get('path')
  if (!path) return null
  return { kind: 'file', path, name, dir: false, size: Number(params.get('size')) || 0, modified: Number(params.get('modified')) || 0 }
}

/**
 * calmimg:// URLs: small phone images (photo and chat thumbnails, app icons).
 * The main process serves them from its disk cache and asks the phone only
 * for ones it has never seen, so <img> tags load them straight, with no
 * base64 strings in the window.
 */
export const IMAGE_SCHEME = 'calmimg'
export type ImageKind = 'photo' | 'chat' | 'icon' | 'mms' | 'file'

export const imageUrl = (kind: ImageKind, phoneId: string, id: string) =>
  `${IMAGE_SCHEME}://${kind}/${encodeURIComponent(phoneId)}/${encodeURIComponent(id)}`

export function imageFromUrl(url: string): { kind: ImageKind; phoneId: string; id: string } | null {
  let parsed: URL
  try {
    parsed = new URL(url)
  } catch {
    return null
  }
  const kind = parsed.host as ImageKind
  const [, phoneId, id] = parsed.pathname.split('/')
  if (!['photo', 'chat', 'icon', 'mms', 'file'].includes(kind) || !phoneId || !id) return null
  return { kind, phoneId: decodeURIComponent(phoneId), id: decodeURIComponent(id) }
}

/** A phone file's picture is kept by its path, size and time, so a file that changed gets a new one. */
export const thumbId = (file: { path: string; size: number; modified: number }) => `${file.size}:${file.modified}:${file.path}`
export const fileOfThumb = (id: string) => id.replace(/^\d+:-?\d+:/, '')

export type Preview = 'image' | 'video' | 'pdf' | 'text' | 'none'

const IMAGE = ['jpg', 'jpeg', 'png', 'gif', 'webp', 'bmp', 'avif', 'svg']
const VIDEO = ['mp4', 'webm', 'mov', 'm4v', 'mkv', '3gp']
const TEXT = ['txt', 'md', 'csv', 'json', 'log', 'xml', 'html', 'htm', 'css', 'js', 'ts', 'kt', 'java', 'py', 'yml', 'yaml', 'ini', 'conf', 'srt', 'vtt', 'sh']

/** How the viewer can show a file, from its name and the phone's mime type. */
export function previewOf(name: string, mime?: string): Preview {
  const ext = name.split('.').pop()?.toLowerCase() ?? ''
  if (IMAGE.includes(ext)) return 'image'
  if (VIDEO.includes(ext)) return 'video'
  if (ext === 'pdf' || mime === 'application/pdf') return 'pdf'
  if (TEXT.includes(ext) || mime?.startsWith('text/')) return 'text'
  return 'none'
}
