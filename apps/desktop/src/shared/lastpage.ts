// The main window opens on the page that was left last time, beside the
// window's place. Pure, so what is kept and what it opens on can be tested.

import type { View } from './bridge'

const PAGES: readonly View[] = ['home', 'notifications', 'messages', 'calls', 'photos', 'files', 'apps', 'lists', 'chats', 'time', 'settings']

/**
 * The page to open on: [asked] when the window was opened for one, else the
 * [saved] one when it still names a page, else Home. A page that can't work
 * now (no phone paired, or not in this phone's build) falls back to Home in
 * the window itself, as it does when the phone changes.
 */
export function startPage(asked: string | null | undefined, saved: string | null | undefined): View {
  for (const page of [asked, saved]) if (page && (PAGES as readonly string[]).includes(page)) return page as View
  return 'home'
}
