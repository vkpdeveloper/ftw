import { useState } from 'react'
import type { Snapshot, UnlockStatus } from '../../shared/bridge'
import { calm, useSnapshotPart } from '../lib/calm'
import { GhostButton, Group, Row, Sheet, SolidButton, Switch, useToast } from '../ui/kit'

function unlockWords(status: UnlockStatus, nearbyOff: boolean): string {
  if (status.unlockOn) {
    if (status.note) return status.note
    return nearbyOff
      ? 'Turn on Nearby on your phone too, so this Mac knows it is close by'
      : `When you sit down with ${status.phoneName ?? 'your phone'} close by`
  }
  if (!status.phoneOffersUnlock) return 'First turn on Unlock this computer for this Mac on your phone, in Settings > Computers'
  return 'Types your password for you when your phone is close by, over USB or the same Wi-Fi'
}

function sudoWords(status: UnlockStatus): string {
  if (status.sudoOn) return `sudo in Terminal shows the command on ${status.phoneName ?? 'your phone'} first. Your password still works.`
  if (!status.phoneOffersSudo) return 'First turn on Approve admin commands for this Mac on your phone, in Settings > Computers'
  return 'Approve sudo in Terminal with your fingerprint on the phone'
}

function authWords(status: UnlockStatus): string {
  if (status.authStale)
    return 'Unlock with phone was turned off or moved to another phone, so admin prompts ask for your password. Turn this off and on again to use the phone.'
  if (status.authOn)
    return `Admin prompts in System Settings, Finder and installers ask ${status.phoneName ?? 'your phone'} for your fingerprint first. Your password still works. Keychain prompts still ask for the password.`
  if (!status.unlockOn) return 'First set up Unlock this Mac with my phone'
  return 'Answer "… is trying to modify system settings" with your fingerprint. Keychain prompts still ask for the password.'
}

/**
 * Settings > Phone as a remote, the unlock part: Unlock with phone and
 * Approve sudo on my phone (main/unlock.ts). Each is off until set up here
 * and turned on for this Mac on the phone.
 */
export function PhoneUnlock() {
  const status = useSnapshotPart((s) => s.unlock)
  const settings = useSnapshotPart((s) => s.settings)
  const nearby = useSnapshotPart((s) => s.nearby)
  const toast = useToast()
  const [asking, setAsking] = useState(false)
  const [password, setPassword] = useState('')
  const [working, setWorking] = useState(false)
  const set = (patch: Partial<Snapshot['settings']>) => void calm.invoke('setSettings', patch)
  if (!status?.unlockSupported && !status?.sudoSupported) return null

  const close = () => {
    setAsking(false)
    setPassword('')
  }
  const setUp = async () => {
    setWorking(true)
    const outcome = await calm.invoke('unlockSetup', password)
    setWorking(false)
    setPassword('')
    if (outcome.ok) setAsking(false)
    toast(outcome.message)
  }
  const sudo = async (on: boolean) => {
    setWorking(true)
    const outcome = await calm.invoke(on ? 'sudoInstall' : 'sudoUninstall')
    setWorking(false)
    toast(outcome.message)
  }
  const auth = async (on: boolean) => {
    setWorking(true)
    const outcome = await calm.invoke(on ? 'authInstall' : 'authUninstall')
    setWorking(false)
    toast(outcome.message)
  }

  return (
    <Group label="Unlock with phone">
      {status.unlockSupported ? (
        <Row
          title="Unlock this Mac with my phone"
          sub={unlockWords(status, nearby.state === 'phone_off')}
          dim={!status.unlockOn && !status.phoneOffersUnlock}
          trailing={
            <Switch
              label="Unlock this Mac with my phone"
              checked={status.unlockOn}
              onChange={(on) => {
                if (!on) void calm.invoke('unlockForget').then(() => toast('Your password is typed by hand again'))
                else if (status.phoneOffersUnlock) setAsking(true)
                else toast('Turn on Unlock this computer for this Mac on your phone first')
              }}
            />
          }
        />
      ) : null}
      {status.unlockOn ? (
        <Row
          title="Ask on phone first"
          sub="Each unlock waits for your fingerprint on the phone"
          trailing={<Switch label="Ask on phone first" checked={settings.unlockAskFirst} onChange={(on) => set({ unlockAskFirst: on })} />}
        />
      ) : null}
      {status.sudoSupported ? (
        <Row
          title="Approve sudo on my phone"
          sub={sudoWords(status)}
          dim={(!status.sudoOn && !status.phoneOffersSudo) || working}
          trailing={
            <Switch
              label="Approve sudo on my phone"
              checked={status.sudoOn}
              onChange={(on) => {
                if (working) return
                if (on && !status.phoneOffersSudo) return toast('Turn on Approve admin commands for this Mac on your phone first')
                void sudo(on)
              }}
            />
          }
        />
      ) : null}
      {status.authSupported ? (
        <Row
          title="Admin prompts with my phone"
          sub={authWords(status)}
          dim={(!status.authOn && !status.authStale && !status.unlockOn) || working}
          trailing={
            <Switch
              label="Admin prompts with my phone"
              checked={status.authOn || status.authStale}
              onChange={(on) => {
                if (working) return
                if (on && !status.unlockOn) return toast('Set up Unlock this Mac with my phone first')
                void auth(on)
              }}
            />
          }
        />
      ) : null}
      {status.authOn && (status.authProblem || status.authLast) ? (
        <div className="flex items-center gap-3 px-[18px] pb-3 text-[12.5px] text-muted">
          <p className="min-w-0 flex-1">{status.authProblem ?? status.authLast}</p>
          {status.authFix ? (
            <GhostButton
              onClick={() => {
                if (!working) void auth(true)
              }}
            >
              {status.authProblem?.includes('Press Update') ? 'Update' : 'Fix'}
            </GhostButton>
          ) : null}
        </div>
      ) : null}
      <Sheet open={asking} onClose={close} title="Unlock with phone">
        <div className="space-y-3 px-1 text-[14px] text-muted">
          <p>Type the password you use to unlock this Mac. It stays on this Mac, locked with a key only your phone holds.</p>
          <p>
            Unlocking works over USB or the same Wi-Fi, with the phone close by and unlocked by you in the last few minutes. After a restart, type it once
            yourself.
          </p>
        </div>
        <input
          type="password"
          autoFocus
          className="selectable mt-4 h-12 w-full rounded-full bg-surface px-5 text-[14.5px] outline-none focus:bg-surface-strong"
          placeholder="Login password"
          value={password}
          onChange={(e) => setPassword(e.target.value)}
          onKeyDown={(e) => {
            if (e.key === 'Enter' && password && !working) void setUp()
          }}
        />
        <div className="mt-5 flex justify-end gap-2">
          <GhostButton onClick={close}>Cancel</GhostButton>
          <SolidButton disabled={!password || working} onClick={() => void setUp()}>
            {working ? 'Setting up…' : 'Set up'}
          </SolidButton>
        </div>
      </Sheet>
    </Group>
  )
}
