async function render() {
  const { deep } = await chrome.storage.local.get('deep')
  if (deep?.goal) document.getElementById('goal').textContent = deep.goal
  const left = document.getElementById('left')
  if (!deep?.active) {
    left.textContent = 'Deep mode is over. Go back to open the page.'
    return
  }
  if (deep.endsAt) {
    const minutes = Math.max(0, Math.ceil((deep.endsAt - Date.now()) / 60_000))
    left.textContent = `This site is back in ${minutes} min.`
  } else {
    left.textContent = 'This site is back when deep mode ends.'
  }
}
chrome.storage.onChanged.addListener(render)
setInterval(render, 30_000)
void render()
