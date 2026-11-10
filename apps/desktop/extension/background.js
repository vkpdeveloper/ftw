// Talks to the CalmOS desktop app on this computer and turns its deep mode
// state into declarativeNetRequest redirect rules.
const URL_BASE = 'ws://127.0.0.1:47812/'
let socket = null
let pinger = null

async function token() {
  const { token } = await chrome.storage.local.get('token')
  return typeof token === 'string' ? token.trim() : ''
}

async function setStatus(status) {
  await chrome.storage.local.set({ status })
}

async function connect() {
  if (socket && (socket.readyState === WebSocket.OPEN || socket.readyState === WebSocket.CONNECTING)) return
  const key = await token()
  if (!key) {
    await setStatus('no-key')
    return
  }
  const ws = new WebSocket(`${URL_BASE}?token=${encodeURIComponent(key)}`)
  socket = ws
  ws.onopen = () => {
    void setStatus('connected')
    clearInterval(pinger)
    // A message every 20 s keeps the service worker alive while connected.
    pinger = setInterval(() => ws.readyState === WebSocket.OPEN && ws.send('ping'), 20_000)
  }
  ws.onmessage = (event) => {
    try {
      const message = JSON.parse(event.data)
      if (message.type === 'state') void apply(message)
    } catch {
      // Ignore anything that is not our JSON.
    }
  }
  ws.onclose = () => {
    clearInterval(pinger)
    if (socket === ws) socket = null
    void setStatus('offline')
  }
}

function cleanSite(site) {
  return String(site)
    .trim()
    .toLowerCase()
    .replace(/^https?:\/\//, '')
    .replace(/\/.*$/, '')
    .replace(/^www\./, '')
}

async function apply(state) {
  const live = state.active && (!state.endsAt || state.endsAt > Date.now())
  const sites = live ? [...new Set((state.sites || []).map(cleanSite).filter(Boolean))] : []
  await chrome.storage.local.set({ deep: { active: live, goal: state.goal || '', endsAt: state.endsAt || null, sites } })
  const old = await chrome.declarativeNetRequest.getDynamicRules()
  await chrome.declarativeNetRequest.updateDynamicRules({
    removeRuleIds: old.map((rule) => rule.id),
    addRules: sites.map((site, i) => ({
      id: i + 1,
      priority: 1,
      action: { type: 'redirect', redirect: { extensionPath: '/blocked.html' } },
      // requestDomains also matches subdomains.
      condition: { requestDomains: [site], resourceTypes: ['main_frame'] },
    })),
  })
  await chrome.alarms.clear('end')
  if (live && state.endsAt) chrome.alarms.create('end', { when: state.endsAt })
}

chrome.alarms.onAlarm.addListener((alarm) => {
  if (alarm.name === 'end') void apply({ active: false })
  if (alarm.name === 'reconnect') void connect()
})

chrome.storage.onChanged.addListener((changes) => {
  if (!changes.token) return
  socket?.close()
  socket = null
  void connect()
})

chrome.runtime.onInstalled.addListener(() => {
  chrome.alarms.create('reconnect', { periodInMinutes: 0.5 })
  void connect()
})
chrome.runtime.onStartup.addListener(() => void connect())
void connect()
