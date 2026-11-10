// calmfile:// URLs: how windows show a phone photo or file at full size. The
// main process fetches the item into its cache and serves it, so <img>, PDF
// frames and <video> can load it like any page resource.
import type { PhoneItem } from './bridge'

export const ITEM_SCHEME = 'calmfile'

export function itemUrl(item: PhoneItem): string {
  const params =
    item.kind === 'photo'
      ? new URLSearchParams({ photo: item.id, name: item.name })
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
  const path = params.get('path')
  if (!path) return null
  return { kind: 'file', path, name, dir: false, size: Number(params.get('size')) || 0, modified: Number(params.get('modified')) || 0 }
}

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
