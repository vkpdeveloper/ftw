// For the CI test only (test-mac-auth.sh), never a real Mac: stands in for
// the CalmOS app on the plugin's socket and answers as the phone would, with
// the app's own code for the reply (unlockcore.ts) and a test phone key.
// What it answers comes from a mode file, read on each request:
//   ok       signed by the phone key, with the right password
//   wrongpw  signed by the phone key, with a wrong password
//   badsig   signed by another key, with the right password
//   no       the phone said no
//
//   bun test-mac-auth-app.ts <socket> <phone key PEM> <mode file> <password file>
import { createPrivateKey, generateKeyPairSync, sign } from 'node:crypto'
import { readFileSync, rmSync } from 'node:fs'
import { createServer } from 'node:net'
import { authPayload, authReply, parsePamLine, sealForPlugin } from '../../src/main/unlockcore'

const [socket, keyPath, modePath, passwordPath] = process.argv.slice(2)
const phone = createPrivateKey(readFileSync(keyPath))
const stranger = generateKeyPairSync('ec', { namedCurve: 'prime256v1' }).privateKey
const pluginKey = readFileSync('/etc/calmos/auth.pub', 'utf8').trim()
const password = readFileSync(passwordPath, 'utf8').trim()

rmSync(socket, { force: true })
const server = createServer((conn) => {
  let text = ''
  conn.on('data', (chunk) => {
    text += chunk.toString('utf8')
    const end = text.indexOf('\n')
    if (end < 0) return
    const ask = parsePamLine(text.slice(0, end + 1))
    const mode = readFileSync(modePath, 'utf8').trim()
    let reply = authReply(null, null, 'the phone said no')
    if (ask?.kind === 'auth' && mode !== 'no') {
      const payload = authPayload(ask.nonce, ask.user, ask.host, ask.right, ask.client)
      const signature = sign('sha256', payload, mode === 'badsig' ? stranger : phone).toString('base64')
      reply = authReply(signature, sealForPlugin(pluginKey, ask.nonce, mode === 'wrongpw' ? `${password}-wrong` : password))
    }
    console.log(`app: ${ask?.kind === 'auth' ? `${ask.right} for ${ask.user}` : 'a line it cannot read'}, answering ${mode}`)
    conn.end(reply)
  })
})
server.listen(socket, () => console.log(`app: listening on ${socket}`))
