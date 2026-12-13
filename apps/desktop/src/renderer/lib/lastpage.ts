// The last page the main window showed, kept across restarts so it opens
// there again (shared/lastpage.ts).

import { startPage } from '../../shared/lastpage'
import type { View } from '../../shared/bridge'

const KEY = 'calmos.lastPage'

function saved(): string | null {
  try {
    return localStorage.getItem(KEY)
  } catch {
    return null
  }
}

/** Where the window opens: the page asked for in its address, else the one left last. */
export const firstPage = (): View => startPage(new URLSearchParams(location.search).get('view'), saved())

export function keepPage(view: View) {
  try {
    localStorage.setItem(KEY, view)
  } catch {
    // Storage full or off: the window opens on Home next time.
  }
}
