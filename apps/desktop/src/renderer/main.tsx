import { MotionConfig } from 'motion/react'
import { StrictMode, type ReactNode } from 'react'
import { createRoot } from 'react-dom/client'
import './styles.css'
import { calm, useSnapshot } from './lib/calm'
import { useLook } from './lib/look'
import { App } from './App'
import { Bar } from './windows/Bar'
import { CallPopup } from './windows/CallPopup'
import { Mirror } from './windows/Mirror'

function Root({ children }: { children: ReactNode }) {
  const snap = useSnapshot()
  useLook(snap.phone?.appearance)
  return <MotionConfig reducedMotion="user">{children}</MotionConfig>
}

const screens = { main: App, bar: Bar, call: CallPopup, mirror: Mirror }
const Screen = screens[calm.windowKind]
if (calm.windowKind === 'bar' || calm.windowKind === 'call') document.body.classList.add('transparent')
document.documentElement.dataset.os = navigator.userAgent.includes('Mac') ? 'mac' : 'other'

createRoot(document.getElementById('root')!).render(
  <StrictMode>
    <Root>
      <Screen />
    </Root>
  </StrictMode>,
)
