// File paths out of what a file manager puts on the clipboard.

const unescape = (text: string) =>
  text.replace(/&(lt|gt|quot|apos|amp);/g, (_, name: string) => ({ lt: '<', gt: '>', quot: '"', apos: "'", amp: '&' })[name] ?? '')

/** macOS: the plist Finder and CalmOS's own Copy write, an array of paths. */
export const pathsInPlist = (plist: string): string[] => [...plist.matchAll(/<string>([^<]*)<\/string>/g)].map((m) => unescape(m[1])).filter((path) => path.startsWith('/'))

/** Linux: a file:// address per line, # lines are comments. */
export const pathsInUriList = (list: string): string[] =>
  list
    .split(/\r?\n/)
    .filter((line) => line.startsWith('file://'))
    .flatMap((line) => {
      try {
        return [decodeURIComponent(new URL(line).pathname)]
      } catch {
        return []
      }
    })
