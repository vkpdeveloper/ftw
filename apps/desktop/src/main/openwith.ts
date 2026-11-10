// Apps on this computer that can open a kind of file, for the Open with menu.
// macOS asks Launch Services; Linux reads the desktop entries' mime caches.
// Windows has no list, only its own Open with dialog.
import { execFile } from 'node:child_process'
import { existsSync, readFileSync } from 'node:fs'
import { homedir } from 'node:os'
import { extname, join } from 'node:path'
import { promisify } from 'node:util'

const run = promisify(execFile)

/** [id] is the app's path: an .app bundle on macOS, a .desktop file on Linux. */
export interface ComputerApp {
  id: string
  name: string
  isDefault: boolean
}

/** The default app first, then the rest by name, each name once. */
export function orderApps(apps: ComputerApp[]): ComputerApp[] {
  const sorted = [...apps].sort((a, b) => Number(b.isDefault) - Number(a.isDefault) || a.name.localeCompare(b.name))
  const byName = new Map<string, ComputerApp>()
  for (const app of sorted) if (!byName.has(app.name)) byName.set(app.name, app)
  return [...byName.values()]
}

// Launch Services by extension; files it knows nothing about fall back to the
// apps that open any data, like Finder does.
const MAC_SCRIPT = `ObjC.import('AppKit')
function run(argv) {
  const UTType = $.NSClassFromString('UTType')
  const ws = $.NSWorkspace.sharedWorkspace
  let type = argv[0] ? UTType.typeWithFilenameExtension(argv[0]) : null
  let urls = type && !type.isNil() ? ws.URLsForApplicationsToOpenContentType(type) : null
  if (!urls || urls.count === 0) {
    type = UTType.typeWithIdentifier('public.data')
    urls = ws.URLsForApplicationsToOpenContentType(type)
  }
  const def = ws.URLForApplicationToOpenContentType(type)
  const fm = $.NSFileManager.defaultManager
  const out = []
  for (let i = 0; i < urls.count; i++) {
    const path = urls.objectAtIndex(i).path.js
    out.push({ id: path, name: fm.displayNameAtPath(path).js.replace(/\\.app$/, ''), isDefault: !def.isNil() && def.path.js === path })
  }
  return JSON.stringify(out)
}`

async function macApps(name: string): Promise<ComputerApp[]> {
  const { stdout } = await run('osascript', ['-l', 'JavaScript', '-e', MAC_SCRIPT, extname(name).slice(1).toLowerCase()])
  return JSON.parse(stdout) as ComputerApp[]
}

/** Desktop ids listed for [mime] in one mimeinfo.cache. */
export function idsForMime(cache: string, mime: string): string[] {
  const line = cache.split('\n').find((l) => l.startsWith(`${mime}=`))
  return line ? line.slice(mime.length + 1).split(';').map((id) => id.trim()).filter(Boolean) : []
}

/** The Name= of a desktop entry, or null when it is hidden. */
export function desktopEntryName(entry: string): string | null {
  let inMain = false
  let name: string | null = null
  for (const raw of entry.split('\n')) {
    const line = raw.trim()
    if (line.startsWith('[')) inMain = line === '[Desktop Entry]'
    else if (!inMain) continue
    else if (line === 'Hidden=true') return null
    else if (line.startsWith('Name=') && name === null) name = line.slice(5)
  }
  return name
}

function linuxDataDirs(): string[] {
  const home = process.env.XDG_DATA_HOME || join(homedir(), '.local/share')
  return [home, ...(process.env.XDG_DATA_DIRS || '/usr/local/share:/usr/share').split(':').filter(Boolean)]
}

async function linuxApps(mime: string): Promise<ComputerApp[]> {
  const dirs = linuxDataDirs().map((d) => join(d, 'applications'))
  const read = (path: string) => (existsSync(path) ? readFileSync(path, 'utf8') : '')
  const ids = new Set<string>()
  for (const dir of dirs) for (const id of idsForMime(read(join(dir, 'mimeinfo.cache')), mime)) ids.add(id)
  const fallback = await run('xdg-mime', ['query', 'default', mime]).catch(() => ({ stdout: '' }))
  const defaultId = fallback.stdout.trim()
  if (defaultId) ids.add(defaultId)
  const apps: ComputerApp[] = []
  for (const id of ids) {
    const path = dirs.map((dir) => join(dir, id)).find(existsSync)
    const name = path ? desktopEntryName(read(path)) : null
    if (path && name) apps.push({ id: path, name, isDefault: id === defaultId })
  }
  if (!apps.length && mime.startsWith('text/') && mime !== 'text/plain') return linuxApps('text/plain')
  return apps
}

/** Apps that can open a file called [name] of type [mime], default first. Empty when unknown. */
export async function appsFor(name: string, mime: string): Promise<ComputerApp[]> {
  try {
    if (process.platform === 'darwin') return orderApps(await macApps(name))
    if (process.platform === 'linux') return orderApps(await linuxApps(mime))
  } catch {
    // No list, the menu still offers the default app and Other.
  }
  return []
}

/** Opens [file] with the app [appId] from appsFor, or with an app the user picked. */
export async function openWith(file: string, appId: string): Promise<boolean> {
  try {
    if (process.platform === 'darwin' && appId.endsWith('.app') && existsSync(appId)) {
      await run('open', ['-a', appId, file])
      return true
    }
    if (process.platform === 'linux' && appId.endsWith('.desktop') && existsSync(appId)) {
      await run('gio', ['launch', appId, file])
      return true
    }
  } catch {
    // fall through
  }
  return false
}

/** Windows' own "How do you want to open this file?" dialog. */
export async function windowsOpenAs(file: string): Promise<boolean> {
  try {
    await run('rundll32.exe', ['shell32.dll,OpenAs_RunDLL', file])
    return true
  } catch {
    return false
  }
}
