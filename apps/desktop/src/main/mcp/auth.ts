// Tokens and request checks for the agents' MCP server. Node built-ins only, so tests run without Electron.
import { createHash, randomBytes, randomUUID, timingSafeEqual } from 'node:crypto'
import type { AgentToken } from '../../shared/bridge'
import { isAgentAppId, type AgentAppId } from '../../shared/agentapps'

export const MCP_PORT = 47813
export const MCP_PATH = '/mcp'
export const TOKEN_PREFIX = 'calmos_'
/** What the phone shows of an agent's name, at most. */
export const MAX_AGENT_NAME = 40
export const DEFAULT_AGENT_NAME = 'Claude Code'

export const mcpUrl = (port = MCP_PORT) => `http://127.0.0.1:${port}${MCP_PATH}`

/** A new token: 32 random bytes, base64url, after "calmos_". */
export function newToken(): string {
  return TOKEN_PREFIX + randomBytes(32).toString('base64url')
}

export function hashToken(token: string): string {
  return createHash('sha256').update(token, 'utf8').digest('hex')
}

/** An agent's name as the phone shows it: printable, one line, at most 40 characters. */
export function cleanAgentName(name: unknown): string {
  if (typeof name !== 'string') return DEFAULT_AGENT_NAME
  const clean = name
    .replace(/[\u0000-\u001f\u007f-\u009f\u200b-\u200f\u2028-\u202e\u2066-\u2069\ufeff]/g, ' ')
    .replace(/\s+/g, ' ')
    .trim()
  const chars = [...clean]
  const cut = chars.length > MAX_AGENT_NAME ? chars.slice(0, MAX_AGENT_NAME).join('').trimEnd() : clean
  return cut || DEFAULT_AGENT_NAME
}

/** A new agent and its token, for [app] when one was picked; only the token's hash is kept. */
export function makeAgent(name: unknown, now: number, app?: AgentAppId): { agent: AgentToken; token: string } {
  const token = newToken()
  const agent: AgentToken = { id: randomUUID(), name: cleanAgentName(name), hash: hashToken(token), createdAt: now }
  return { agent: isAgentAppId(app) ? { ...agent, app } : agent, token }
}

/** The agent whose token this is, compared in constant time against every agent. */
export function agentForToken(agents: readonly AgentToken[], token: string | null): AgentToken | null {
  if (!token || !token.startsWith(TOKEN_PREFIX) || token.length > 200) return null
  const presented = Buffer.from(hashToken(token), 'hex')
  let found: AgentToken | null = null
  for (const agent of agents) {
    const kept = Buffer.from(agent.hash, 'hex')
    if (kept.length !== presented.length) continue
    if (timingSafeEqual(kept, presented) && !found) found = agent
  }
  return found
}

/** The token in an `Authorization: Bearer …` header. */
export function bearerToken(header: string | string[] | undefined): string | null {
  const value = Array.isArray(header) ? header[0] : header
  const match = /^\s*Bearer\s+(\S+)\s*$/i.exec(value ?? '')
  return match ? match[1] : null
}

/** Only this computer's own names for the server: a web page on any other name (DNS rebinding) is turned away. */
export function hostAllowed(host: string | undefined, port: number): boolean {
  if (!host) return false
  const value = host.toLowerCase()
  return value === `127.0.0.1:${port}` || value === `localhost:${port}`
}

/** Settings' agents as saved, keeping only well formed ones. */
export function cleanAgents(value: unknown): AgentToken[] {
  if (!Array.isArray(value)) return []
  const agents: AgentToken[] = []
  const seen = new Set<string>()
  for (const item of value) {
    if (typeof item !== 'object' || item === null) continue
    const { id, name, hash, createdAt, lastUsed, app, installed } = item as Record<string, unknown>
    if (typeof id !== 'string' || !id || seen.has(id)) continue
    if (typeof hash !== 'string' || !/^[0-9a-f]{64}$/.test(hash)) continue
    seen.add(id)
    agents.push({
      id,
      name: cleanAgentName(name),
      hash,
      createdAt: typeof createdAt === 'number' && Number.isFinite(createdAt) ? createdAt : 0,
      ...(typeof lastUsed === 'number' && Number.isFinite(lastUsed) ? { lastUsed } : {}),
      ...(isAgentAppId(app) ? { app } : {}),
      ...(isAgentAppId(app) && installed === true ? { installed: true as const } : {}),
    })
  }
  return agents
}
