import { execFile } from 'node:child_process'
import { existsSync, mkdirSync, writeFileSync } from 'node:fs'
import { homedir } from 'node:os'
import { join } from 'node:path'
import type { CallAudioStatus } from '../shared/bridge'

// Linux only: PipeWire's Bluetooth stack can play the hands-free (headset)
// role, so the phone sends call audio to this computer like to earbuds.
// Not tested on hardware; it needs a Bluetooth adapter and a phone to pair.

function run(cmd: string, args: string[]): Promise<string | null> {
  return new Promise((resolve) => {
    execFile(cmd, args, { timeout: 5000 }, (error, stdout) => resolve(error ? null : stdout))
  })
}

const configDir = () => join(process.env.XDG_CONFIG_HOME ?? join(homedir(), '.config'), 'wireplumber')
const newConfig = () => join(configDir(), 'wireplumber.conf.d', '51-calmos-hfp.conf')
const oldConfig = () => join(configDir(), 'bluetooth.lua.d', '51-calmos-hfp.lua')

const NEW_CONFIG = `# Written by CalmOS: lets this computer act as a hands-free headset for a phone.
monitor.bluez.properties = {
  bluez5.roles = [ a2dp_sink a2dp_source bap_sink bap_source hsp_hs hsp_ag hfp_hf hfp_ag ]
  bluez5.hfphsp-backend = "native"
}
`

const OLD_CONFIG = `-- Written by CalmOS: lets this computer act as a hands-free headset for a phone.
bluez_monitor.properties["bluez5.headset-roles"] = "[ hsp_hs hsp_ag hfp_hf hfp_ag ]"
bluez_monitor.properties["bluez5.hfphsp-backend"] = "native"
`

async function wireplumberVersion(): Promise<string | null> {
  const out = await run('wireplumber', ['--version'])
  return out?.match(/(\d+\.\d+\.\d+)/)?.[1] ?? null
}

export async function callAudioStatus(): Promise<CallAudioStatus> {
  if (process.platform === 'darwin') {
    return {
      supported: false,
      reason: 'macOS cannot act as a Bluetooth headset for a phone, so calls stay on the phone.',
      checks: [],
      configured: false,
    }
  }
  if (process.platform === 'win32') {
    return {
      supported: false,
      reason: 'Windows has no public way for apps to act as a headset for a phone yet, so calls stay on the phone.',
      checks: [],
      configured: false,
    }
  }
  const [pactl, wp, bt] = await Promise.all([run('pactl', ['info']), wireplumberVersion(), run('bluetoothctl', ['show'])])
  const pipewire = !!pactl && /pipewire/i.test(pactl)
  const adapter = !!bt && /Controller/.test(bt)
  const powered = !!bt && /Powered: yes/.test(bt)
  const configured = existsSync(newConfig()) || existsSync(oldConfig())
  return {
    supported: true,
    configured,
    checks: [
      { label: 'PipeWire sound', ok: pipewire, detail: pipewire ? undefined : 'This needs PipeWire with its Pulse layer.' },
      { label: 'WirePlumber', ok: !!wp, detail: wp ?? 'Not found.' },
      { label: 'Bluetooth adapter', ok: adapter, detail: adapter ? (powered ? 'On' : 'Turn Bluetooth on.') : 'No adapter found.' },
      { label: 'Headset role turned on', ok: configured },
    ],
  }
}

/** Writes the WirePlumber config for the hands-free role and restarts WirePlumber (user session only). */
export async function callAudioSetup(): Promise<CallAudioStatus> {
  if (process.platform !== 'linux') return callAudioStatus()
  const version = await wireplumberVersion()
  const legacy = !!version && version.startsWith('0.4')
  const file = legacy ? oldConfig() : newConfig()
  mkdirSync(join(file, '..'), { recursive: true })
  writeFileSync(file, legacy ? OLD_CONFIG : NEW_CONFIG)
  await run('systemctl', ['--user', 'restart', 'wireplumber'])
  return callAudioStatus()
}
