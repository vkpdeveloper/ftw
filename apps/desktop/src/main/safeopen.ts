import { extname } from 'node:path'

/**
 * File types safe to hand to the system's default app: pictures, video,
 * audio, PDF, plain text and macro-free office documents. Anything else
 * (programs, scripts, web pages, installers, shortcuts) could run code when
 * opened, so it is only shown in its folder.
 */
const SAFE = new Set([
  // Pictures
  '.jpg', '.jpeg', '.png', '.gif', '.webp', '.heic', '.heif', '.avif', '.bmp', '.tif', '.tiff',
  // Video
  '.mp4', '.m4v', '.mov', '.webm', '.mkv', '.avi', '.3gp',
  // Audio
  '.mp3', '.m4a', '.aac', '.wav', '.ogg', '.oga', '.opus', '.flac', '.amr',
  // Documents
  '.pdf', '.txt', '.md', '.csv', '.docx', '.xlsx', '.pptx', '.odt', '.ods', '.odp',
])

/** Whether a file named [name] may be opened with its default app rather than shown in its folder. */
export function safeToOpen(name: string): boolean {
  return SAFE.has(extname(name).toLowerCase())
}
