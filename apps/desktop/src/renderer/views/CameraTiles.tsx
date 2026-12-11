import { Camera01Icon, CameraVideoIcon, FileScanIcon } from '@hugeicons/core-free-icons'
import type { IconSvgElement } from '@hugeicons/react'
import { useState, type ComponentType, type ReactNode } from 'react'
import { calm, useHasFeature } from '../lib/calm'
import { useToast } from '../ui/kit'

type TileProps = { icon: IconSvgElement; label: string; tip: ReactNode; on?: boolean; onClick: () => void; children?: ReactNode }

/**
 * Home's phone camera buttons: a photo or a scan that lands on this computer,
 * and the live camera window. [Tile] is Home's own button, so they match.
 */
export function CameraTiles({ Tile }: { Tile: ComponentType<TileProps> }) {
  const hasCamera = useHasFeature('camera')
  const toast = useToast()
  const [busy, setBusy] = useState<'photo' | 'document' | null>(null)
  if (!hasCamera) return null

  const shoot = async (mode: 'photo' | 'document') => {
    if (busy) {
      toast('The phone is still waiting for the last one')
      return
    }
    setBusy(mode)
    toast(mode === 'document' ? 'Scan the document on your phone' : 'Take the photo on your phone')
    const result = await calm.invoke('cameraShot', mode)
    setBusy(null)
    // Success shows as a notification, which also reaches you if you switched apps meanwhile.
    if (!result.ok) toast(result.code === 'denied' || result.code === 'busy' || result.code === 'unsupported' ? result.msg : 'The phone could not do that')
  }

  return (
    <>
      <Tile icon={Camera01Icon} label="Take a photo" tip="Take a photo with the phone, then paste it here" on={busy === 'photo'} onClick={() => void shoot('photo')} />
      <Tile icon={FileScanIcon} label="Scan a document" tip="Scan a document with the phone, it lands in Downloads" on={busy === 'document'} onClick={() => void shoot('document')} />
      <Tile icon={CameraVideoIcon} label="Phone camera" tip="Use the phone as a camera here, the phone asks first" onClick={() => void calm.invoke('openCamera')} />
    </>
  )
}
