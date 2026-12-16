// The agents' MCP server: Streamable HTTP on 127.0.0.1, JSON replies only. Node built-ins only; main/index.ts wires the phone and settings.
import { createServer, type IncomingMessage, type Server, type ServerResponse } from 'node:http'
import type { AgentToken } from '../../shared/bridge'
import type { AgentAppId } from '../../shared/agentapps'
import { agentForToken, bearerToken, hostAllowed, MCP_PATH, MCP_PORT } from './auth'
import { handleBody } from './rpc'
import { DEV } from './devrun'
import { callTool, endAgent, hasTool, phoneFor, phonesOf, toolList, type AgentState, type ToolDeps } from './tools'

/** Bodies are JSON-RPC messages; nothing an agent sends is near this. */
export const MAX_BODY = 1 << 20
/** An agent's last use is saved at most this often. */
export const USED_EVERY_MS = 60_000
/**
 * An agent that made no call for this long is done for now: its session on the phone
 * ends (agent.end), so the phone lets its screen sleep and drops its notification.
 * Its next call starts a new one. MCP over plain HTTP has no session to close.
 */
export const AGENT_IDLE_MS = 60_000

export interface AgentServerDeps extends ToolDeps {
  /** 0 picks a free port (tests). */
  port?: number
  version: string
  /** The agents that may connect now, from settings. */
  agents: () => readonly AgentToken[]
  /** An agent made a call; at most once a minute per agent. */
  used?: (id: string, at: number) => void
  /** The server started, stopped or failed to start. */
  changed?: () => void
  /** [AGENT_IDLE_MS], shorter in tests. */
  idleMs?: number
}

interface Entry {
  /** The agent's key id: stays the same when the person renames it. */
  id: string
  name: string
  /** The coding agent its key was made for, when one was picked. */
  app?: AgentAppId
  state: AgentState
  /** Tool calls under way. */
  calls: number
  /** Ends the agent's session on the phone once it made no call for [AGENT_IDLE_MS]. */
  idle?: ReturnType<typeof setTimeout>
}

export class AgentServer {
  private server: Server | null = null
  /** A start under way, so a quick off and on never opens the port twice. */
  private starting: Promise<void> | null = null
  private boundPort: number | null = null
  private readonly entries = new Map<string, Entry>()
  private readonly usedAt = new Map<string, number>()
  /** Why it isn't listening, after a start that failed. */
  error: string | null = null

  constructor(private readonly deps: AgentServerDeps) {}

  get listening(): boolean {
    return this.server !== null
  }

  /** The port it listens on, once it does. */
  get port(): number {
    return this.boundPort ?? this.deps.port ?? MCP_PORT
  }

  start(): Promise<void> {
    if (this.server) return Promise.resolve()
    this.starting ??= this.listen().finally(() => {
      this.starting = null
    })
    return this.starting
  }

  private listen(): Promise<void> {
    const wanted = this.deps.port ?? MCP_PORT
    return new Promise((resolve) => {
      const server = createServer((req, res) => {
        this.handle(req, res).catch(() => {
          if (!res.headersSent) this.json(res, 500, { error: 'Something went wrong' })
          else res.end()
        })
      })
      let up = false
      server.on('error', (error: NodeJS.ErrnoException) => {
        if (up) return
        this.error = error.code === 'EADDRINUSE' ? `Port ${wanted} is taken by another app on this computer` : `It could not start: ${error.message}`
        this.deps.changed?.()
        resolve()
      })
      server.listen(wanted, '127.0.0.1', () => {
        up = true
        const address = server.address()
        this.boundPort = typeof address === 'object' && address ? address.port : wanted
        this.server = server
        this.error = null
        this.deps.changed?.()
        resolve()
      })
    })
  }

  /** Stops listening and ends every agent's session on the phone. */
  async stop(): Promise<void> {
    await this.starting
    const server = this.server
    this.server = null
    this.boundPort = null
    this.error = null
    if (server) {
      await new Promise<void>((resolve) => {
        server.close(() => resolve())
        server.closeAllConnections()
      })
    }
    const entries = [...this.entries.values()]
    this.entries.clear()
    for (const entry of entries) clearTimeout(entry.idle)
    await Promise.all(entries.map((entry) => endAgent(entry, phoneFor(entry.state, phonesOf(this.deps)))))
    this.deps.changed?.()
  }

  /** An agent was removed: its session on the phone ends now. */
  async forget(id: string): Promise<void> {
    const entry = this.entries.get(id)
    this.entries.delete(id)
    this.usedAt.delete(id)
    if (entry) clearTimeout(entry.idle)
    if (entry) await endAgent(entry, phoneFor(entry.state, phonesOf(this.deps)))
  }

  private json(res: ServerResponse, status: number, body: unknown, headers: Record<string, string> = {}) {
    const text = JSON.stringify(body)
    res.writeHead(status, { 'content-type': 'application/json', 'cache-control': 'no-store', 'content-length': Buffer.byteLength(text), ...headers })
    res.end(text)
  }

  private entry(agent: AgentToken): Entry {
    let entry = this.entries.get(agent.id)
    if (!entry) {
      entry = { id: agent.id, name: agent.name, state: {}, calls: 0 }
      this.entries.set(agent.id, entry)
    }
    entry.name = agent.name
    entry.app = agent.app
    return entry
  }

  /** One tool call; once the agent's calls are all done, its session on the phone ends if it makes none for [AGENT_IDLE_MS]. */
  private async call(entry: Entry, name: string, args: unknown) {
    clearTimeout(entry.idle)
    entry.idle = undefined
    entry.calls++
    try {
      return await callTool(name, args, entry, this.deps)
    } finally {
      entry.calls--
      if (entry.calls === 0) this.idleLater(entry)
    }
  }

  private idleLater(entry: Entry) {
    clearTimeout(entry.idle)
    entry.idle = setTimeout(() => {
      entry.idle = undefined
      // Gone from the server meanwhile (stop, forget): those ended it already.
      if (entry.calls > 0 || ![...this.entries.values()].includes(entry)) return
      void endAgent(entry, phoneFor(entry.state, phonesOf(this.deps)))
    }, this.deps.idleMs ?? AGENT_IDLE_MS)
    entry.idle.unref?.()
  }

  private markUsed(id: string) {
    const now = (this.deps.now ?? Date.now)()
    if (now - (this.usedAt.get(id) ?? -Infinity) < USED_EVERY_MS) return
    this.usedAt.set(id, now)
    this.deps.used?.(id, now)
  }

  private async handle(req: IncomingMessage, res: ServerResponse) {
    // Only this computer's own names, and never a web page: blocks DNS rebinding and pages posting to localhost.
    if (!hostAllowed(req.headers.host, this.port)) return this.json(res, 403, { error: 'Only http://127.0.0.1:' + this.port + MCP_PATH + ' is served here' })
    if (req.headers.origin !== undefined) return this.json(res, 403, { error: 'Requests from web pages are not allowed' })
    const path = (req.url ?? '').split('?')[0]
    if (path !== MCP_PATH && path !== `${MCP_PATH}/`) return this.json(res, 404, { error: 'Not found' })
    if (req.method !== 'POST') return this.json(res, 405, { error: 'Use POST' }, { allow: 'POST' })
    const agent = agentForToken(this.deps.agents(), bearerToken(req.headers.authorization))
    if (!agent) return this.json(res, 401, { error: 'Missing or unknown token. Add this agent in CalmOS Settings > AI agents.' }, { 'www-authenticate': 'Bearer realm="calmos"' })
    if (!/^application\/json\b/i.test(req.headers['content-type'] ?? '')) return this.json(res, 415, { error: 'Send JSON' })
    const declared = Number(req.headers['content-length'])
    if (Number.isFinite(declared) && declared > MAX_BODY) return this.json(res, 413, { error: 'Too large' }, { connection: 'close' })
    const text = await readBody(req, MAX_BODY)
    if (text === null) return this.json(res, 413, { error: 'Too large' }, { connection: 'close' })
    const entry = this.entry(agent)
    this.markUsed(agent.id)
    const reply = await handleBody(text, {
      version: this.deps.version,
      // Dev Mode's tools only while a paired phone offers it; an agent sees them from its next session.
      listTools: () => toolList(phonesOf(this.deps).some((p) => p.features.includes(DEV))),
      hasTool,
      callTool: (name, args) => this.call(entry, name, args),
    })
    if (reply.status === 202) {
      res.writeHead(202, { 'cache-control': 'no-store', 'content-length': 0 })
      res.end()
      return
    }
    this.json(res, reply.status, reply.body)
  }
}

/** The body as text, or null past [limit] bytes (the rest is read and dropped). */
function readBody(req: IncomingMessage, limit: number): Promise<string | null> {
  return new Promise((resolve, reject) => {
    const chunks: Buffer[] = []
    let size = 0
    let over = false
    req.on('data', (chunk: Buffer) => {
      size += chunk.length
      if (size > limit) over = true
      if (!over) chunks.push(chunk)
    })
    req.on('end', () => resolve(over ? null : Buffer.concat(chunks).toString('utf8')))
    req.on('error', reject)
  })
}
