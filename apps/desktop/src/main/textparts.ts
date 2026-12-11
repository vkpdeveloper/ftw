import { extname } from 'node:path'

/**
 * Kinds of picture text attachment this computer opens in their app. Anyone
 * can text the phone and pick an attachment's name, so anything else (a
 * program, a script, a shortcut) is only shown in its folder, never run.
 */
const OPENABLE = new Set([
  '.jpg',
  '.jpeg',
  '.png',
  '.gif',
  '.webp',
  '.heic',
  '.heif',
  '.bmp',
  '.mp4',
  '.m4v',
  '.mov',
  '.3gp',
  '.3gpp',
  '.3g2',
  '.webm',
  '.mp3',
  '.m4a',
  '.aac',
  '.amr',
  '.awb',
  '.ogg',
  '.oga',
  '.opus',
  '.wav',
  '.vcf',
  '.pdf',
  '.txt',
])

export const isOpenablePart = (path: string) => OPENABLE.has(extname(path).toLowerCase())

/** An MMS part id is the phone's row number: digits only, so it can name a folder as it is. */
export const isPartId = (partId: unknown): partId is string => typeof partId === 'string' && /^\d{1,19}$/.test(partId)

/** The attachment's own name as a plain file name in its folder, or [fallback]. */
export const partFileName = (name: unknown, fallback: string) =>
  (typeof name === 'string' ? name.split(/[\\/]/).pop() ?? '' : '')
    .replace(/[\\/:*?"<>|\x00-\x1f]/g, '_')
    .replace(/^[.\s]+/, '')
    .slice(0, 120) || fallback
