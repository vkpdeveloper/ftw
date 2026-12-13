import { createContext, useContext } from 'react'
import type { View } from '../../shared/bridge'

export const NavContext = createContext<(view: View) => void>(() => {})
export const useNavigate = () => useContext(NavContext)

/**
 * The chat the Chats page opens on next, set by the bar's Continue in
 * Assistant before the page mounts. null opens a new chat. Read when the
 * page mounts and dropped after, so it opens on it once.
 */
let chatTarget: { chatId: string | null; used: boolean } | null = null
export function openChatNext(chatId: string | null) {
  chatTarget = { chatId, used: false }
}
export function chatToOpen(): { chatId: string | null } | null {
  return chatTarget && !chatTarget.used ? chatTarget : null
}
export function chatOpened() {
  if (chatTarget) chatTarget.used = true
}
