import { Camera01Icon, CameraVideoIcon, FileScanIcon } from '@hugeicons/core-free-icons'
import type { IconSvgElement } from '@hugeicons/react'
import { useState, type ComponentType } from 'react'
import { calm } from '../lib/calm'
import { useSaveLabel } from '../lib/savefolder'
import { useToast } from '../ui/kit'

export type CameraTileProps = { icon: IconSvgElement; label: string; sub: string; busy?: boolean; onClick: () => void }

/**
 * Home's phone camera tiles: a photo or a scan that lands on this computer,
 * and the live camera window. [Tile] is Home's own labeled tile, so they
 * match the rest of Send and do. The caller checks the camera feature.
 */
export function CameraTiles({ Tile }: { Tile: ComponentType<CameraTileProps> }) {
  const toast = useToast()
  const folder = useSaveLabel()
  const [busy, setBusy] = useState<'photo' | 'document' | null>(null)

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
      <Tile icon={Camera01Icon} label="Take a photo" sub={busy === 'photo' ? 'Waiting for the phone' : `Copied and saved to ${folder}`} busy={busy === 'photo'} onClick={() => void shoot('photo')} />
      <Tile icon={FileScanIcon} label="Scan a document" sub={busy === 'document' ? 'Waiting for the phone' : `Saved to ${folder}`} busy={busy === 'document'} onClick={() => void shoot('document')} />
      <Tile icon={CameraVideoIcon} label="Phone as webcam" sub="Camera for calls here" onClick={() => void calm.invoke('openCamera')} />
    </>
  )
}
