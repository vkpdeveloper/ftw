// Draws the CalmOS mark (a grey-blue disc in a dark ring on black, like the
// phone's launcher icon) as PNGs: the app icon and the tray icons.
// Run with `bun scripts/make-icons.ts`; outputs go to resources/.
import { mkdirSync, writeFileSync } from 'node:fs'
import { join } from 'node:path'
import { png, type Rgba } from './png'

const CLEAR: Rgba = [0, 0, 0, 0]

/** Rounded square (superellipse) test, for the macOS-style app tile. */
function inTile(x: number, y: number, size: number, inset: number): boolean {
  const half = (size - inset * 2) / 2
  const dx = Math.abs(x - size / 2) / half
  const dy = Math.abs(y - size / 2) / half
  return dx ** 5 + dy ** 5 <= 1
}

function appIcon(size: number): Buffer {
  const inset = size * 0.1
  return png(size, (x, y) => {
    if (!inTile(x, y, size, inset)) return CLEAR
    const d = Math.hypot(x - size / 2, y - size / 2) / size
    if (d < 0.205) return [0x86, 0x9c, 0xab, 255]
    if (d < 0.27) return [0x1d, 0x1f, 0x21, 255]
    return [0, 0, 0, 255]
  })
}

/** Ring plus disc in one colour, for menu bars and tray areas. */
function trayIcon(size: number, color: Rgba): Buffer {
  return png(size, (x, y) => {
    const d = Math.hypot(x - size / 2, y - size / 2) / size
    if (d < 0.22) return color
    if (d > 0.33 && d < 0.44) return color
    return CLEAR
  })
}

const out = join(import.meta.dir, '..', 'resources')
mkdirSync(out, { recursive: true })
writeFileSync(join(out, 'icon.png'), appIcon(1024))
writeFileSync(join(out, 'trayTemplate.png'), trayIcon(16, [0, 0, 0, 255]))
writeFileSync(join(out, 'trayTemplate@2x.png'), trayIcon(32, [0, 0, 0, 255]))
writeFileSync(join(out, 'tray.png'), trayIcon(32, [0xd5, 0xdd, 0xe2, 255]))
console.log(`icons written to ${out}`)
