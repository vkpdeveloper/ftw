import { MotionConfig } from 'motion/react'
import { StrictMode, type ComponentType, type ReactNode } from 'react'
import { createRoot } from 'react-dom/client'
import './styles.css'
import type { CalmBridge } from '../shared/bridge'
import { cache, calm, useSnapshotPart } from './lib/calm'
import { useLiquidLook, useLook } from './lib/look'

function Root({ children }: { children: ReactNode }) {
  const appearance = useSnapshotPart((s) => s.phone?.appearance)
  // Banners are always dark, in the phone's font.
  useLook(calm.windowKind === 'banner' ? { theme: 'dark', ink: '#fff', font: appearance?.font ?? 'system' } : appearance)
  useLiquidLook(calm.windowKind === 'banner' || calm.windowKind === 'call')
  return <MotionConfig reducedMotion="user">{children}</MotionConfig>
}

// Each window loads only its own code: the banner, bar and call windows stay small.
const screens: Record<CalmBridge['windowKind'], () => Promise<ComponentType>> = {
  main: () => import('./App').then((m) => m.App),
  bar: () => import('./windows/Bar').then((m) => m.Bar),
  call: () => import('./windows/CallPopup').then((m) => m.CallPopup),
  mirror: () => import('./windows/Mirror').then((m) => m.Mirror),
  banner: () => import('./windows/Banners').then((m) => m.Banners),
  camera: () => import('./windows/PhoneCamera').then((m) => m.PhoneCamera),
}
if (calm.windowKind === 'bar' || calm.windowKind === 'call' || calm.windowKind === 'banner' || calm.windowKind === 'mirror') document.body.classList.add('transparent')
document.documentElement.dataset.os = navigator.userAgent.includes('Mac') ? 'mac' : 'other'

// The main window starts on what was kept from the phone last time, so its first frame already has content.
const seeded = calm.windowKind === 'main' ? calm.invoke('cachedAnswers').then((answers) => cache.seed(answers), () => {}) : null

void Promise.all([screens[calm.windowKind](), seeded]).then(([Screen]) => {
  createRoot(document.getElementById('root')!).render(
    <StrictMode>
      <Root>
        <Screen />
      </Root>
    </StrictMode>,
  )
})
