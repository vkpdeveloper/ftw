import { useState } from 'react'
import type { SecretsStatus } from '../../shared/bridge'
import { calm, useSnapshotPart } from '../lib/calm'
import { GhostButton, Group, Row, Segmented, Sheet, SolidButton, Switch, useToast } from '../ui/kit'

type Approver = SecretsStatus['approver']

const APPROVER_WORDS: Record<Approver, string> = {
  phone: 'your phone',
  touchid: 'Touch ID',
  either: 'your phone, or Touch ID when the phone is away',
}

/** Wraps a path for a shell line. */
const quote = (path: string) => `'${path.replace(/'/g, `'\\''`)}'`

function secretsWords(status: SecretsStatus): string {
  if (status.secretsOn) {
    const n = status.count === 1 ? '1 saved' : `${status.count} saved`
    return `${n}. Each use asks ${APPROVER_WORDS[status.approver]}.`
  }
  if (!status.phoneOffersSecrets && !status.touchIdSupported)
    return 'First turn on Passwords and SSH keys for this computer on your phone, in Settings > Computers'
  return 'Git passwords and tokens for your scripts, opened with a fingerprint instead of typed'
}

/**
 * Settings > Phone as a remote, the secrets part (main/secrets.ts): saved
 * passwords for Git and scripts that open after your phone or Touch ID says
 * yes, and an SSH key that lives on the phone. Both off until set up here.
 */
export function PhoneSecrets() {
  const status = useSnapshotPart((s) => s.secrets)
  const toast = useToast()
  const [choosing, setChoosing] = useState(false)
  const [approver, setApprover] = useState<Approver>('phone')
  const [working, setWorking] = useState(false)
  if (!status?.supported) return null

  const options: { value: Approver; label: string }[] = status.touchIdSupported
    ? [
        { value: 'phone', label: 'Phone' },
        { value: 'touchid', label: 'Touch ID' },
        { value: 'either', label: 'Either' },
      ]
    : [{ value: 'phone', label: 'Phone' }]

  const copy = (text: string, done = 'Copied') =>
    void navigator.clipboard.writeText(text).then(
      () => toast(done),
      () => toast("Couldn't copy"),
    )

  const turnOn = async () => {
    setWorking(true)
    const outcome = await calm.invoke('secretsOn', approver)
    setWorking(false)
    if (outcome.ok) setChoosing(false)
    toast(outcome.message)
  }
  const ssh = async (on: boolean) => {
    if (!on) {
      await calm.invoke('sshOff')
      return toast('ssh uses your other keys again')
    }
    setWorking(true)
    const outcome = await calm.invoke('sshSetup')
    setWorking(false)
    toast(outcome.message)
  }
  const cli = quote(status.cliPath)

  return (
    <Group label="Passwords and SSH keys">
      <Row
        title="Saved passwords"
        sub={secretsWords(status)}
        dim={working}
        trailing={
          <Switch
            label="Saved passwords"
            checked={status.secretsOn}
            onChange={(on) => {
              if (working) return
              if (on) {
                setApprover(status.approver)
                return setChoosing(true)
              }
              void calm.invoke('secretsOff').then(() => toast('Saved passwords are forgotten, here and on your phone'))
            }}
          />
        }
      />
      {status.secretsOn ? (
        <>
          <Row
            title="Who approves"
            sub={APPROVER_WORDS[status.approver]}
            trailing={<GhostButton onClick={() => (setApprover(status.approver), setChoosing(true))}>Change</GhostButton>}
          />
          <Row
            title="Use it from Terminal"
            sub={`${cli} secret set NAME, then secret get NAME`}
            trailing={<GhostButton onClick={() => copy(`${cli} secret set `, 'Copied. Paste it in Terminal and add a name.')}>Copy</GhostButton>}
          />
          <Row
            title="Use it for Git"
            sub="Git asks before each push or pull that needs a password"
            trailing={
              <GhostButton
                onClick={() => copy(`git config --global credential.helper ${quote(`${status.cliPath} git-credential`)}`, 'Copied. Run it in Terminal once.')}
              >
                Copy
              </GhostButton>
            }
          />
        </>
      ) : null}
      <Row
        title="Sign in with SSH from my phone"
        sub={
          status.sshOn
            ? `ssh asks ${status.phoneName ?? 'your phone'} for a fingerprint. The key never leaves the phone.`
            : status.phoneOffersSsh
              ? 'An SSH key that lives on your phone, for GitHub and your servers'
              : 'First turn on Passwords and SSH keys for this computer on your phone, in Settings > Computers'
        }
        dim={(!status.sshOn && !status.phoneOffersSsh) || working}
        trailing={
          <Switch
            label="Sign in with SSH from my phone"
            checked={status.sshOn}
            onChange={(on) => {
              if (working) return
              if (on && !status.phoneOffersSsh) return toast('Turn on Passwords and SSH keys for this computer on your phone first')
              void ssh(on)
            }}
          />
        }
      />
      {status.sshOn && status.sshPublicKey ? (
        <>
          <Row
            title="Public key"
            sub="Add it to GitHub, or to authorized_keys on your servers"
            trailing={<GhostButton onClick={() => copy(status.sshPublicKey!)}>Copy</GhostButton>}
          />
          <Row
            title="Point ssh at it"
            sub="One line for ~/.ssh/config, under Host * or one host"
            trailing={<GhostButton onClick={() => copy(`IdentityAgent ${quote(status.sshSocket)}`, 'Copied. Add it to ~/.ssh/config.')}>Copy</GhostButton>}
          />
        </>
      ) : null}
      <Sheet open={choosing} onClose={() => setChoosing(false)} title="Saved passwords">
        <div className="space-y-3 px-1 text-[14px] text-muted">
          <p>Secrets you save with the calmos command stay on this computer, locked. Each time one is used, it opens only after you say yes.</p>
          {status.touchIdSupported ? (
            <p>With Touch ID, the key that opens them stays on this Mac, in its keychain. With your phone, only the phone holds it.</p>
          ) : null}
          <p>This does not answer macOS’s own password prompts, like Keychain Access or System Settings.</p>
        </div>
        <div className="mt-4">
          <Segmented label="Who approves" options={options} value={approver} onChange={setApprover} />
        </div>
        <div className="mt-5 flex justify-end gap-2">
          <GhostButton onClick={() => setChoosing(false)}>Cancel</GhostButton>
          <SolidButton disabled={working} onClick={() => void turnOn()}>
            {working ? 'Setting up…' : 'Turn on'}
          </SolidButton>
        </div>
      </Sheet>
    </Group>
  )
}
