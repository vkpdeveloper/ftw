// The lines that connect an agent to CalmOS's MCP server, shown once with a new token (Settings > AI agents, docs/agents.md).

export interface AgentSetup {
  id: 'claude' | 'codex' | 'json'
  label: string
  /** Where it goes, when that isn't a terminal. */
  where?: string
  text: string
}

export function agentSetups(token: string, url: string): AgentSetup[] {
  return [
    { id: 'claude', label: 'Claude Code', text: `claude mcp add --transport http calmos ${url} --header "Authorization: Bearer ${token}"` },
    { id: 'codex', label: 'Codex', where: '~/.codex/config.toml', text: `[mcp_servers.calmos]\nurl = "${url}"\nhttp_headers = { "Authorization" = "Bearer ${token}" }` },
    { id: 'json', label: 'Any MCP client', where: 'JSON', text: JSON.stringify({ mcpServers: { calmos: { type: 'http', url, headers: { Authorization: `Bearer ${token}` } } } }) },
  ]
}
