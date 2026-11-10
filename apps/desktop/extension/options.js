const input = document.getElementById('token')
const statusLine = document.getElementById('status')

const TEXT = {
  connected: 'Connected to CalmOS.',
  offline: 'CalmOS is not running, or the key is wrong.',
  'no-key': 'Paste the key from CalmOS, Settings, Deep mode on this computer.',
}

async function render() {
  const { token, status: state, deep } = await chrome.storage.local.get(['token', 'status', 'deep'])
  if (document.activeElement !== input) input.value = token || ''
  let text = TEXT[state] || TEXT['no-key']
  if (state === 'connected' && deep?.active) text += ` Deep mode is on, ${deep.sites.length} site${deep.sites.length === 1 ? '' : 's'} blocked.`
  statusLine.textContent = text
}

document.getElementById('save').addEventListener('click', async () => {
  await chrome.storage.local.set({ token: input.value.trim() })
  input.blur()
})
input.addEventListener('keydown', (e) => {
  if (e.key === 'Enter') document.getElementById('save').click()
})
chrome.storage.onChanged.addListener(render)
void render()
