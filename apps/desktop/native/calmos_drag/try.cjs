
const { app, BrowserWindow } = require('electron'); const fs = require('fs'); const path = require('path')
const t0 = Date.now(); const log = (...a) => console.log(' ', ((Date.now() - t0) / 1000).toFixed(2), ...a)
const u32 = (n) => { const b = Buffer.alloc(4); b.writeUInt32LE(n); return b }
const text = (s) => Buffer.concat([u32(s.length), Buffer.from(s, 'utf16le'), Buffer.alloc(s.length % 2 ? 2 : 0)])
const body = Buffer.concat([u32(1), text('application/x-calmos-phone-files'), text('2')]); const mark = Buffer.concat([u32(body.length), body])
app.whenReady().then(async () => {
  const win = new BrowserWindow({ x: 200, y: 200, width: 500, height: 300, show: true })
  win.webContents.on('console-message', (e) => log('page:', e.message))
  await win.loadURL('data:text/html,' + encodeURIComponent(`<body style="height:100vh;margin:0">x<script>
    let n = 0; for (const t of ['dragenter','dragover','drop','dragleave','dragend']) addEventListener(t, (e) => { if (t === 'dragover' && n++ > 1) return e.preventDefault(); console.log(t, JSON.stringify([...e.dataTransfer.types]), 'allowed ' + e.dataTransfer.effectAllowed, 'files ' + e.dataTransfer.files.length, 'mark ' + e.dataTransfer.getData('application/x-calmos-phone-files')); e.preventDefault(); if (t === 'dragover') e.dataTransfer.dropEffect = 'move' })</script>`))
  win.focus(); await new Promise((r) => setTimeout(r, 1000))
  const a = require('./build/mac/calmos_drag.node')
  log('window', JSON.stringify(win.getBounds()), 'start', a.start(win.getNativeWindowHandle(), [{ name: 'Try film.mp4', dir: false }, { name: 'Try folder', dir: true }], mark,
    (i, p, token) => { log('wanted', i, p); setTimeout(() => { try { if (i) { fs.mkdirSync(p); fs.writeFileSync(path.join(p, 'in.txt'), 'x') } else fs.writeFileSync(p, 'film'); log('wrote', i); a.done(token, true) } catch (e) { log('could not', e.message); a.done(token, false) } }, 300) },
    (op, inside) => log('ended', op, 'inside', inside)))
  setTimeout(() => { log('desktop:', fs.readdirSync(path.join(require('os').homedir(), 'Desktop')).join(', ')); app.exit(0) }, 7000)
})
