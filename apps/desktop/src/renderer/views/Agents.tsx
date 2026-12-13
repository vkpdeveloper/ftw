import { Add01Icon, Copy01Icon } from '@hugeicons/core-free-icons'
import { useState } from 'react'
import type { AgentServerStatus, LivePhone, NewAgent } from '../../shared/bridge'
import { agentSetups } from '../../shared/agentsetup'
import { calm, timeAgo, useNow, useSnapshotPart } from '../lib/calm'
import { Group, Icon, Pill, PillField, Row, Sheet, SolidButton, Switch, useToast } from '../ui/kit'

const SUGGESTED = ['Claude Code', 'Codex']

/** The switch row's second line: whether agents can reach the phone now, and if not, what to do. */
function statusWords(on: boolean, server: AgentServerStatus, phone: LivePhone | null, computer: string): string {
  if (!on) return 'Off'
  if (server.error) return server.error
  if (!server.on) return 'Starting…'
  if (!phone?.connected) return "Your phone isn't connected, so agents have nothing to use yet"
  if (!phone.features.includes('agent')) return `Turn on AI agents for ${computer} on the phone. It needs the full build of CalmOS.`
  return `Ready at ${server.url}`
}

/** Settings > AI agents: the switch for the local MCP server, the agents that may connect, and adding one (docs/agents.md). */
export function AgentsSettings() {
  const settings = useSnapshotPart((s) => s.settings)
  const server = useSnapshotPart((s) => s.agentServer)
  const phone = useSnapshotPart((s) => s.phone)
  const computer = useSnapshotPart((s) => s.desktopName)
  const now = useNow(30_000)
  const [adding, setAdding] = useState(false)
  const [confirm, setConfirm] = useState<string | null>(null)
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
          <Row
            key={agent.id}
            title={agent.name}
            sub={confirm === agent.id ? `${agent.name} won't be able to use your phone anymore` : agent.lastUsed ? `Last used ${timeAgo(agent.lastUsed, now).toLowerCase()}` : 'Not used yet'}
            dim={!on && confirm !== agent.id}
            trailing={
              confirm === agent.id ? (
                <div className="flex gap-2">
                  <Pill onClick={() => setConfirm(null)}>Keep</Pill>
                  <Pill
                    active
                    onClick={() => {
                      setConfirm(null)
                      void calm.invoke('agentRemove', agent.id)
                    }}
                  >
                    Remove
                  </Pill>
                </div>
              ) : (
                <Pill onClick={() => setConfirm(agent.id)}>Remove</Pill>
              )
            }
          />
        ))}
        <Row title="Add an agent" sub="Makes a key for one agent to connect with" onClick={() => setAdding(true)} trailing={<Icon icon={Add01Icon} size={17} className="text-ink/50" />} />
      </Group>
      <div className="space-y-1.5 px-1.5 pt-2 text-[12.5px] leading-snug text-muted">
        <p>An agent on this computer can see your phone's screen, tap, type and open apps, and use your notifications, texts, calls and files.</p>
        <p>On the phone, turn on Settings &gt; Computers &gt; {computer} &gt; AI agents, and Control from computers.</p>
        <p>Sending, posting and paying wait for your OK on the phone. Payment and banking apps stay off-limits. Stop in the phone's notification cuts agents off.</p>
      </div>
      <AddAgentSheet open={adding} onClose={() => setAdding(false)} url={server.url} />
    </>
  )
}

/** Names the agent, makes its key, then shows the setup lines once. */
function AddAgentSheet({ open, onClose, url }: { open: boolean; onClose: () => void; url: string }) {
  const [name, setName] = useState(SUGGESTED[0])
  const [made, setMade] = useState<NewAgent | null>(null)
  const [busy, setBusy] = useState(false)
  const close = () => {
    // The key is never shown again, so it leaves memory with the sheet.
    setMade(null)
    setName(SUGGESTED[0])
    onClose()
  }
  const make = async () => {
    if (busy || !name.trim()) return
    setBusy(true)
    try {
      setMade(await calm.invoke('agentAdd', name.trim()))
    } finally {
      setBusy(false)
    }
  }
  return (
    <Sheet open={open} onClose={close} title={made ? `Connect ${made.name}` : 'Add an agent'}>
      {made ? (
        <div className="space-y-4 px-1 pb-2">
          <p className="text-[13.5px] leading-snug text-muted">Copy the setup for your agent now. Its key is shown only this once; to connect again, add the agent again.</p>
          {agentSetups(made.token, url).map((setup) => (
            <SetupBlock key={setup.id} label={setup.where ? `${setup.label}, in ${setup.where}` : setup.label} text={setup.text} />
          ))}
          <div className="flex justify-end pt-1">
            <SolidButton small onClick={close}>
              Done
            </SolidButton>
          </div>
        </div>
      ) : (
        <div className="space-y-3 px-1 pb-2">
          <p className="text-[13.5px] leading-snug text-muted">The phone shows this name while the agent uses it, and when it asks for your OK.</p>
          <PillField value={name} onChange={setName} onSubmit={() => void make()} placeholder="Agent name" autoFocus />
          <div className="flex flex-wrap gap-1.5">
            {SUGGESTED.map((suggestion) => (
              <button
                key={suggestion}
                onClick={() => setName(suggestion)}
                className={`h-7 rounded-full px-2.5 text-[12.5px] ring-1 ${name === suggestion ? 'text-ink ring-ink/40' : 'text-ink/55 ring-ink/15 hover:text-ink hover:ring-ink/35'}`}
              >
                {suggestion}
              </button>
            ))}
          </div>
          <div className="flex justify-end pt-1">
            <SolidButton small disabled={busy || !name.trim()} onClick={() => void make()}>
              Make key
            </SolidButton>
          </div>
        </div>
      )}
    </Sheet>
  )
}

function SetupBlock({ label, text }: { label: string; text: string }) {
  const toast = useToast()
  return (
    <div>
      <div className="flex items-center justify-between gap-3 pb-1.5">
        <div className="text-[13px] font-semibold text-muted">{label}</div>
        <Pill
          onClick={() => {
            void navigator.clipboard.writeText(text).then(
              () => toast('Copied'),
              () => toast("Couldn't copy"),
            )
          }}
        >
          <Icon icon={Copy01Icon} size={15} />
          Copy
        </Pill>
      </div>
      <pre className="selectable whitespace-pre-wrap break-all rounded-[14px] bg-surface px-4 py-3 font-mono text-[12px] leading-relaxed liquid:glass-rim">{text}</pre>
    </div>
  )
}
