import type { NearbyRange, NearbyStatus, Snapshot } from '../../shared/bridge'
import { calm, useSnapshotPart } from '../lib/calm'
import { Group, Row, Segmented, Switch } from '../ui/kit'
import { PhoneSecrets } from './PhoneSecrets'
import { PhoneUnlock } from './PhoneUnlock'

const GRACE = [
  { value: '15', label: '15 s' },
  { value: '30', label: '30 s' },
  { value: '60', label: '1 min' },
  { value: '120', label: '2 min' },
]

const RANGE: { value: NearbyRange; label: string }[] = [
  { value: 'close', label: 'Close by' },
  { value: 'room', label: 'Same room' },
  { value: 'any', label: 'In range' },
]

function nearbyWords(status: NearbyStatus): string {
  switch (status.state) {
    case 'unsupported':
      return status.reason ?? 'Nearby is not available on this computer'
    case 'phone_off':
      return 'Turn on Nearby on your phone first, in Settings > Computers'
    case 'blocked':
      return status.reason ?? 'Bluetooth is off on this computer'
    case 'listening':
      return status.near ? `${status.phoneName ?? 'Your phone'} is near` : `${status.phoneName ?? 'Your phone'} is not near`
  }
}

/** Settings > Phone as a remote: the phone remote and Nearby (docs/companion-protocol-remote.md). */
export function PhoneControl() {
  const settings = useSnapshotPart((s) => s.settings)
  const nearby = useSnapshotPart((s) => s.nearby)
  const os = useSnapshotPart((s) => s.os)
  const set = (patch: Partial<Snapshot['settings']>) => void calm.invoke('setSettings', patch)
  const usable = nearby.state !== 'unsupported'
  return (
    <>
      <Group label="Phone as a remote">
        <Row
          title="Let phone control this computer"
          sub={os === 'darwin' ? 'Music, volume, slides and lock. Keys need Accessibility.' : 'Music, volume, slides and lock'}
          trailing={<Switch label="Let phone control this computer" checked={settings.phoneRemote} onChange={(on) => set({ phoneRemote: on })} />}
        />
        <Row
          title="Lock when my phone walks away"
          sub={nearbyWords(nearby)}
          dim={!usable}
          trailing={usable ? <Switch label="Lock when my phone walks away" checked={settings.nearbyLock} onChange={(on) => set({ nearbyLock: on })} /> : null}
        />
        {usable && settings.nearbyLock ? (
          <>
            <Row
              title="After"
              trailing={
                <div className="w-[260px]">
                  <Segmented options={GRACE} value={String(settings.nearbyGraceS)} onChange={(value) => set({ nearbyGraceS: Number(value) })} />
                </div>
              }
            />
            <Row
              title="Distance"
              trailing={
                <div className="w-[260px]">
                  <Segmented options={RANGE} value={settings.nearbyRange} onChange={(nearbyRange) => set({ nearbyRange })} />
                </div>
              }
            />
            <Row title="Waits while you type" sub="It never locks while the keyboard or mouse is in use" dim />
          </>
        ) : null}
      </Group>
      <PhoneUnlock />
      <PhoneSecrets />
    </>
  )
}
