import { Add01Icon, AiBrain01Icon, ArrowLeft01Icon, CheckmarkCircle02Icon, Copy01Icon } from '@hugeicons/core-free-icons'
import { useEffect, useState } from 'react'
import type { AgentAppState, AgentServerStatus, AgentToken, LivePhone, NewAgent } from '../../shared/bridge'
import { agentApp, AGENT_APPS, setupCommand, setupPrompt, setupSnippet, type AgentApp, type AgentAppId, type Platform } from '../../shared/agentapps'
import { calm, timeAgo, useNow, useSnapshotPart } from '../lib/calm'
import { Group, Icon, Pill, PillField, Row, Sheet, SolidButton, Switch, useToast } from '../ui/kit'
import ampLogo from '../assets/agents/amp.svg'
import antigravityLogo from '../assets/agents/antigravity.svg'
import claudeLogo from '../assets/agents/claude.svg'
import clineLogo from '../assets/agents/cline.svg'
import codexLogo from '../assets/agents/codex.svg'
import copilotLogo from '../assets/agents/copilot.svg'
import cursorLogo from '../assets/agents/cursor.svg'
import devinLogo from '../assets/agents/devin.svg'
import gooseLogo from '../assets/agents/goose.svg'
import kiroLogo from '../assets/agents/kiro.svg'
import opencodeLogo from '../assets/agents/opencode.svg'
import piLogo from '../assets/agents/pi.svg'
import zedLogo from '../assets/agents/zed.svg'

/** Each agent's own logo (assets/agents/README.md). Single colour ones take the text colour, so they read in light and dark. */
const LOGOS: Partial<Record<AgentAppId, { src: string; mono: boolean }>> = {
  claude: { src: claudeLogo, mono: false },
  codex: { src: codexLogo, mono: false },
  opencode: { src: opencodeLogo, mono: true },
  antigravity: { src: antigravityLogo, mono: false },
  cursor: { src: cursorLogo, mono: true },
  copilot: { src: copilotLogo, mono: true },
  windsurf: { src: devinLogo, mono: true },
  zed: { src: zedLogo, mono: true },
  cline: { src: clineLogo, mono: true },
  goose: { src: gooseLogo, mono: true },
  amp: { src: ampLogo, mono: false },
  kiro: { src: kiroLogo, mono: false },
  pi: { src: piLogo, mono: true },
}

/** Shown in place of the key until one is made, so the lines can be read first. */
const KEY_PLACEHOLDER = 'calmos_••••••••'

function AgentLogo({ id, size = 28 }: { id: AgentAppId; size?: number }) {
  const logo = LOGOS[id]
  if (id === 'other') return <Icon icon={AiBrain01Icon} size={size} className="text-ink/70" />
  if (!logo) {
    return (
      <span className="inline-flex items-center justify-center rounded-[8px] bg-ink/[0.08] font-semibold text-ink/75" style={{ width: size, height: size, fontSize: size * 0.5 }} aria-hidden>
        {agentApp(id).name.slice(0, 1)}
      </span>
    )
  }
  if (logo.mono) {
    const mask = `url("${logo.src}") center / contain no-repeat`
    return <span aria-hidden className="inline-block shrink-0 bg-current text-ink" style={{ width: size, height: size, WebkitMask: mask, mask }} />
  }
  return <img src={logo.src} alt="" width={size} height={size} className="shrink-0" draggable={false} />
}

/** The switch row's second line: whether agents can reach the phone now, and if not, what to do. */
function statusWords(on: boolean, server: AgentServerStatus, phone: LivePhone | null, computer: string): string {
  if (!on) return 'Off'
  if (server.error) return server.error
  if (!server.on) return 'Starting…'
  if (!phone?.connected) return "Your phone isn't connected, so agents have nothing to use yet"
  if (!phone.features.includes('agent')) return `Turn on AI agents for ${computer} on the phone. It needs the full build of CalmOS.`
  return `Ready at ${server.url}`
}

/** Settings > AI agents: the switch for the local MCP server, the agents that may connect, and connecting one (docs/agents.md). */
export function AgentsSettings() {
  const settings = useSnapshotPart((s) => s.settings)
  const server = useSnapshotPart((s) => s.agentServer)
  const phone = useSnapshotPart((s) => s.phone)
  const computer = useSnapshotPart((s) => s.desktopName)
  const os = useSnapshotPart((s) => s.os)
  const now = useNow(30_000)
  const [connecting, setConnecting] = useState(false)
  const agents = settings.agents ?? []
  const on = settings.agentsOn === true
  return (
    <>
      <Group label="AI agents">
        <Row
          title="Let AI agents use your phone"
          sub={statusWords(on, server, phone, computer)}
          trailing={<Switch label="Let AI agents use your phone" checked={on} onChange={(value) => void calm.invoke('setSettings', { agentsOn: value })} />}
        />
        {agents.map((agent) => (
          <AgentRow key={agent.id} agent={agent} on={on} now={now} />
        ))}
        <Row title="Connect an agent" sub="Claude Code, Codex, OpenCode, Antigravity and more" onClick={() => setConnecting(true)} trailing={<Icon icon={Add01Icon} size={17} className="text-ink/50" />} />
      </Group>
      <div className="space-y-1.5 px-1.5 pt-2 text-[12.5px] leading-snug text-muted">
        <p>An agent on this computer can see your phone's screen, tap, type and open apps, and use your notifications, texts, calls and files.</p>
        <p>On the phone, turn on Settings &gt; Computers &gt; {computer} &gt; AI agents, and Control from computers.</p>
        <p>Agents work in Auto: what you ask for just happens. Installs, payments, card numbers and security settings stay with you, payment and banking apps stay off-limits, and Stop in the phone's notification cuts agents off.</p>
      </div>
      <ConnectSheet open={connecting} onClose={() => setConnecting(false)} url={server.url} platform={os} />
    </>
  )
}

/** One agent's key: when it was last used, and Remove, which can also take CalmOS out of the settings Install wrote. */
function AgentRow({ agent, on, now }: { agent: AgentToken; on: boolean; now: number }) {
  const toast = useToast()
  const [confirm, setConfirm] = useState(false)
  const app = agent.app ? agentApp(agent.app) : null
  const remove = (fromApp: boolean) => {
    setConfirm(false)
    void calm.invoke('agentRemove', agent.id, fromApp).then(() => toast(fromApp && app ? `Removed from ${app.name}` : `${agent.name} can't use your phone anymore`))
  }
  const sub = confirm
    ? `${agent.name} won't be able to use your phone anymore`
    : [agent.lastUsed ? `Last used ${timeAgo(agent.lastUsed, now).toLowerCase()}` : 'Not used yet', agent.installed && app ? `in ${app.name}’s settings` : ''].filter(Boolean).join(', ')
  return (
    <Row
      title={agent.name}
      sub={sub}
      dim={!on && !confirm}
      leading={app ? <AgentLogo id={app.id} size={22} /> : undefined}
      trailing={
        confirm ? (
          <div className="flex gap-2">
            <Pill onClick={() => setConfirm(false)}>Keep</Pill>
            {agent.installed && app ? (
              <>
                <Pill onClick={() => remove(false)}>Key only</Pill>
                <Pill active onClick={() => remove(true)}>
                  Remove from {app.name}
                </Pill>
              </>
            ) : (
              <Pill active onClick={() => remove(false)}>
                Remove
              </Pill>
            )}
          </div>
        ) : (
          <Pill onClick={() => setConfirm(true)}>Remove</Pill>
        )
      }
    />
  )
}

/** Pick an agent, then Install, a command, or a prompt for it. The key is made on the first of those and shown only while this is open. */
function ConnectSheet({ open, onClose, url, platform }: { open: boolean; onClose: () => void; url: string; platform: Platform }) {
  const [apps, setApps] = useState<AgentAppState[] | null>(null)
  const [picked, setPicked] = useState<AgentAppId | null>(null)
  const refresh = () => void calm.invoke('agentApps').then(setApps, () => setApps([]))
  useEffect(() => {
    if (open) refresh()
  }, [open])
  const close = () => {
    setPicked(null)
    onClose()
  }
  const state = (id: AgentAppId): AgentAppState => apps?.find((a) => a.id === id) ?? { id, found: false, connected: false, via: null }
  return (
    <Sheet open={open} onClose={close} title={picked ? undefined : 'Connect an agent'}>
      {picked ? (
        <AgentSetup key={picked} app={agentApp(picked)} state={state(picked)} url={url} platform={platform} onBack={() => setPicked(null)} onChanged={refresh} />
      ) : (
        <AgentPicker apps={apps} onPick={setPicked} />
      )}
    </Sheet>
  )
}

function AgentPicker({ apps, onPick }: { apps: AgentAppState[] | null; onPick: (id: AgentAppId) => void }) {
  const known = AGENT_APPS.filter((app) => app.id !== 'other')
  const found = apps ? known.filter((app) => apps.some((a) => a.id === app.id && a.found)) : []
  const rest = known.filter((app) => !found.includes(app))
  const tile = (app: AgentApp) => {
    const state = apps?.find((a) => a.id === app.id)
    return (
      <button
        key={app.id}
        onClick={() => onPick(app.id)}
        className="flex h-[86px] flex-col items-center justify-center gap-2 rounded-[16px] bg-surface px-2 text-center transition-colors hover:bg-surface-strong liquid:glass liquid:hover:bg-surface-strong"
      >
        <AgentLogo id={app.id} />
        <span className="flex max-w-full items-center gap-1 truncate text-[12.5px]">
          {app.name}
          {state?.connected ? <Icon icon={CheckmarkCircle02Icon} size={13} className="shrink-0 text-ink/55" /> : null}
        </span>
      </button>
    )
  }
  return (
    <div className="space-y-4 px-1 pb-2">
      <p className="text-[13.5px] leading-snug text-muted">Pick the agent you use. CalmOS adds itself to that agent's settings, or gives you a command or a prompt for it.</p>
      {apps === null ? <p className="text-[13px] text-muted">Looking for agents on this computer…</p> : null}
      {found.length > 0 ? (
        <div>
          <div className="pb-2 text-[13px] font-semibold text-muted">On this computer</div>
          <div className="grid grid-cols-3 gap-2 sm:grid-cols-4">{found.map(tile)}</div>
        </div>
      ) : null}
      {apps !== null ? (
        <div>
          <div className="pb-2 text-[13px] font-semibold text-muted">{found.length > 0 ? 'More agents' : 'Agents'}</div>
          <div className="grid grid-cols-3 gap-2 sm:grid-cols-4">{rest.map(tile)}</div>
        </div>
      ) : null}
      <Row title="Another agent" sub="Any agent that can use an MCP server" leading={<AgentLogo id="other" size={22} />} onClick={() => onPick('other')} />
    </div>
  )
}

function AgentSetup({
  app,
  state,
  url,
  platform,
  onBack,
  onChanged,
}: {
  app: AgentApp
  state: AgentAppState
  url: string
  platform: Platform
  onBack: () => void
  onChanged: () => void
}) {
  const toast = useToast()
  const [name, setName] = useState(app.id === 'other' ? 'My agent' : app.name)
  const [made, setMade] = useState<NewAgent | null>(null)
  const [busy, setBusy] = useState(false)
  const [result, setResult] = useState<{ ok: boolean; message: string } | null>(null)
  const token = made?.token ?? KEY_PLACEHOLDER
  const command = setupCommand(app.id, url, token, platform)
  const snippet = command ? null : setupSnippet(app.id, url, token, platform)

  /** The key for this agent: made once, on the first Install or Copy. */
  const key = async (): Promise<NewAgent | null> => {
    if (made) return made
    const fresh = await calm.invoke('agentAdd', name.trim() || app.name, app.id)
    if (fresh) setMade(fresh)
    return fresh
  }
  const newKey = async () => {
    const fresh = await calm.invoke('agentAdd', name.trim() || app.name, app.id)
    if (fresh) {
      setMade(fresh)
      setResult(null)
      toast('New key made. Install or copy again to use it.')
    }
  }
  const copy = async (what: 'command' | 'snippet' | 'prompt') => {
    const agent = await key()
    if (!agent) return
    const text =
      what === 'prompt' ? setupPrompt(app.id, url, agent.token, platform) : what === 'command' ? setupCommand(app.id, url, agent.token, platform) : setupSnippet(app.id, url, agent.token, platform)?.text
    if (!text) return
    navigator.clipboard.writeText(text).then(
      () => toast(what === 'prompt' ? `Copied. Paste it into ${app.id === 'other' ? 'your agent' : app.name}.` : 'Copied'),
      () => toast("Couldn't copy"),
    )
  }
  const install = async () => {
    if (busy) return
    setBusy(true)
    try {
      const agent = await key()
      if (!agent) return
      const outcome = await calm.invoke('agentInstall', app.id, agent.token)
      setResult(outcome)
      toast(outcome.message)
      onChanged()
    } finally {
      setBusy(false)
    }
  }
  const uninstall = async () => {
    setBusy(true)
    try {
      const outcome = await calm.invoke('agentUninstall', app.id)
      setResult(outcome)
      onChanged()
    } finally {
      setBusy(false)
    }
  }
  const how =
    state.via === 'cli'
      ? `Runs ${app.name}'s own command to add CalmOS for your user.`
      : state.via === 'file' && snippetFile(app, platform)
        ? `Adds CalmOS to ${snippetFile(app, platform)}, keeping everything else in it. A copy of the file is kept next to it.`
        : null
  return (
    <div className="space-y-4 px-1 pb-2">
      <div className="flex items-center gap-3 pt-1">
        <button onClick={onBack} aria-label="All agents" className="flex h-9 w-9 items-center justify-center rounded-full bg-surface hover:bg-surface-strong liquid:glass">
          <Icon icon={ArrowLeft01Icon} size={17} />
        </button>
        <AgentLogo id={app.id} size={30} />
        <div className="min-w-0">
          <div className="display truncate text-[22px]">{app.id === 'other' ? 'Another agent' : `Connect ${app.name}`}</div>
          <div className="text-[12.5px] text-muted">{state.connected ? 'CalmOS is already in its settings' : state.found ? 'On this computer' : 'Not found on this computer'}</div>
        </div>
      </div>
      {app.note ? <p className="text-[13.5px] leading-snug text-muted">{app.note}</p> : null}
      {app.id === 'other' ? (
        <div className="space-y-1.5">
          <div className="text-[13px] font-semibold text-muted">Its name on the phone</div>
          <PillField value={name} onChange={setName} placeholder="Agent name" />
        </div>
      ) : null}

      {how ? (
        <div className="space-y-2 rounded-[18px] bg-surface px-4 py-3.5 liquid:glass-rim">
          <div className="flex items-center justify-between gap-3">
            <div className="min-w-0 text-[13.5px] leading-snug">{how}</div>
            <SolidButton small disabled={busy} onClick={() => void install()}>
              {busy ? 'Installing…' : state.connected ? 'Install again' : 'Install'}
            </SolidButton>
          </div>
          {result ? <div className={`text-[13px] leading-snug ${result.ok ? 'text-ink' : 'text-muted'}`}>{result.message}</div> : null}
          {state.connected && !result ? <div className="text-[12.5px] text-muted">Installing again puts in a new key and stops the old one.</div> : null}
        </div>
      ) : null}

      <div className="text-[13px] font-semibold text-muted">{how ? 'Or set it up yourself' : 'Set it up'}</div>
      {command ? <SetupBlock label="Command for your terminal" text={command} onCopy={() => void copy('command')} /> : null}
      {snippet ? <SetupBlock label={`Add to ${snippet.file}`} text={snippet.text} onCopy={() => void copy('snippet')} /> : null}
      <SetupBlock label={`Prompt for ${app.id === 'other' ? 'your agent' : app.name}`} text={setupPrompt(app.id, url, token, platform)} onCopy={() => void copy('prompt')} tall />
      <p className="text-[12.5px] leading-snug text-muted">
        {made
          ? 'This key is shown only while this is open. It works until you remove it in Settings.'
          : 'Install or Copy makes a key for this agent. Each agent gets its own, and only this computer can use it.'}
      </p>
      <div className="flex flex-wrap justify-end gap-2 pt-1">
        {state.connected && state.via !== null ? (
          <Pill disabled={busy} onClick={() => void uninstall()}>
            Remove from {app.name}
          </Pill>
        ) : null}
        {made ? <Pill onClick={() => void newKey()}>Make a new key</Pill> : null}
      </div>
    </div>
  )
}

const snippetFile = (app: AgentApp, platform: Platform) => setupSnippet(app.id, '', '', platform)?.file ?? null

function SetupBlock({ label, text, onCopy, tall = false }: { label: string; text: string; onCopy: () => void; tall?: boolean }) {
  return (
    <div>
      <div className="flex items-center justify-between gap-3 pb-1.5">
        <div className="min-w-0 truncate text-[13px] text-muted">{label}</div>
        <Pill onClick={onCopy}>
          <Icon icon={Copy01Icon} size={15} />
          Copy
        </Pill>
      </div>
      <pre className={`selectable scroll whitespace-pre-wrap break-all rounded-[14px] bg-surface px-4 py-3 font-mono text-[12px] leading-relaxed liquid:glass-rim ${tall ? 'max-h-40' : 'max-h-56'}`}>{text}</pre>
    </div>
  )
}
