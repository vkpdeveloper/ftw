import { useEffect } from 'react'
import { plainNow } from '../../shared/plainglass'
import type { Appearance } from '../../shared/protocol'
import { useSnapshotPart } from './calm'

const SYSTEM_STACK = "ui-sans-serif, system-ui, -apple-system, 'Segoe UI', 'Cantarell', 'Ubuntu', sans-serif"

/** Phone font ids (FtwFont) to the bundled faces, with each face's display weight. */
const FONTS: Record<string, { family: string; display: number }> = {
  system: { family: SYSTEM_STACK, display: 300 },
  geist: { family: `'Geist', ${SYSTEM_STACK}`, display: 300 },
  geist_serif: { family: `'Geist Serif', serif`, display: 400 },
  geist_mono: { family: `'Geist Mono', ui-monospace, monospace`, display: 300 },
  geist_pixel: { family: `'Geist Pixel', ui-monospace, monospace`, display: 400 },
  inter: { family: `'Inter', ${SYSTEM_STACK}`, display: 300 },
  figtree: { family: `'Figtree', ${SYSTEM_STACK}`, display: 300 },
  google_sans_flex: { family: `'Google Sans Flex', ${SYSTEM_STACK}`, display: 400 },
  outfit: { family: `'Outfit', ${SYSTEM_STACK}`, display: 300 },
  nunito: { family: `'Nunito', ${SYSTEM_STACK}`, display: 400 },
  fraunces: { family: `'Fraunces', serif`, display: 300 },
  jetbrains_mono: { family: `'JetBrains Mono', ui-monospace, monospace`, display: 300 },
}

/** Applies the phone's theme, ink and font to this window, or the system look when unpaired. */
export function useLook(appearance: Appearance | null | undefined) {
  useEffect(() => {
    const root = document.documentElement
    if (!appearance) {
      root.removeAttribute('data-theme')
      root.style.removeProperty('--ink')
      root.style.removeProperty('--font')
      root.style.removeProperty('--display-weight')
      return
    }
    root.dataset.theme = appearance.theme
    if (/^#[0-9a-f]{6}$/i.test(appearance.ink)) root.style.setProperty('--ink', appearance.ink)
    else root.style.setProperty('--ink', appearance.theme === 'dark' ? '#fff' : '#000')
    const font = FONTS[appearance.font] ?? FONTS.system
    root.style.setProperty('--font', font.family)
    root.style.setProperty('--display-weight', String(font.display))
  }, [appearance?.theme, appearance?.ink, appearance?.font])
}

/** True while this Mac draws Liquid glass. Pages style for it with the `liquid:` variant. */
export function useLiquid() {
  return useSnapshotPart((s) => s.os === 'darwin' && s.settings.look === 'liquid')
}

/**
 * Marks the window `data-look="liquid"` so styles.css swaps in the glass
 * tokens, and `data-glass="plain"` while it draws them without blur: in the
 * background, out of sight, in Low Power Mode or with Reduce transparency on.
 * A window that never takes the keyboard ([focusless]: banners, the call
 * card) counts as in front while it shows.
 */
export function useLiquidLook(focusless = false) {
  const liquid = useLiquid()
  const plain = useSnapshotPart((s) => s.plainGlass === true)
  useEffect(() => {
    const root = document.documentElement
    if (liquid) root.dataset.look = 'liquid'
    else delete root.dataset.look
  }, [liquid])
  useEffect(() => {
    const root = document.documentElement
    if (!liquid) {
      delete root.dataset.glass
      return
    }
    // Set on the element, not in state, so a window coming to the front redraws no React tree.
    const apply = () => {
      if (plainNow({ plain, focused: focusless || document.hasFocus(), visible: document.visibilityState === 'visible' })) root.dataset.glass = 'plain'
      else delete root.dataset.glass
    }
    apply()
    window.addEventListener('focus', apply)
    window.addEventListener('blur', apply)
    document.addEventListener('visibilitychange', apply)
    return () => {
      window.removeEventListener('focus', apply)
      window.removeEventListener('blur', apply)
      document.removeEventListener('visibilitychange', apply)
    }
  }, [liquid, plain, focusless])
}
