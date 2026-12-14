// calmos secret / calmos git-credential: talks to CalmOS over its secrets
// socket (main/secrets.ts), one JSON line each way. Run through the `calmos`
// wrapper beside this file.
import { realpathSync } from 'node:fs'
import { connect } from 'node:net'
import { homedir, userInfo } from 'node:os'
import { join } from 'node:path'
import { pathToFileURL } from 'node:url'

const USAGE = `usage:
  calmos secret set NAME      reads the secret from stdin, or asks for it hidden
  calmos secret get NAME      asks your phone or Touch ID, then prints it
  calmos secret rm NAME
  calmos secret ls
  calmos git-credential get|store|erase   (git config credential.helper "/path/to/calmos git-credential")`

export function socketPath(platform = process.platform) {
  if (platform === 'darwin') return join(homedir(), 'Library', 'Application Support', 'CalmOS', 'calmos-secret.sock')
  return join('/run/user', String(userInfo().uid), 'calmos-secret.sock')
}

export function ask(request, path = socketPath()) {
  return new Promise((resolve, reject) => {
    const socket = connect(path)
    let text = ''
    socket.setEncoding('utf8')
    socket.on('connect', () => socket.write(JSON.stringify(request) + '\n'))
    socket.on('data', (chunk) => (text += chunk))
    socket.on('error', (e) =>
      reject(new Error(e.code === 'ENOENT' || e.code === 'ECONNREFUSED' ? 'CalmOS is not running, or Saved passwords is off in its Settings' : e.message)),
    )
    socket.on('end', () => {
      try {
        resolve(JSON.parse(text.trim()))
      } catch {
        reject(new Error('CalmOS gave no answer'))
      }
    })
  })
}

function readStdin() {
  return new Promise((resolve) => {
    let text = ''
    process.stdin.setEncoding('utf8')
    process.stdin.on('data', (chunk) => (text += chunk))
    process.stdin.on('end', () => resolve(text))
  })
}

/** Asks for a secret on the terminal without showing it. */
function readHidden(prompt) {
  return new Promise((resolve) => {
    process.stderr.write(prompt)
    const stdin = process.stdin
    stdin.setRawMode(true)
    stdin.setEncoding('utf8')
    let text = ''
    const done = (value) => {
      stdin.setRawMode(false)
      stdin.pause()
      stdin.removeListener('data', onData)
      process.stderr.write('\n')
      resolve(value)
    }
    const onData = (chunk) => {
      for (const c of chunk) {
        if (c === '\r' || c === '\n') return done(text)
        if (c === '\u0003') return done(null)
        if (c === '\u007f' || c === '\b') text = text.slice(0, -1)
        else text += c
      }
    }
    stdin.on('data', onData)
    stdin.resume()
  })
}

/** git's key=value lines (git-credential(1)). */
export function parseGitInput(text) {
  const out = {}
  for (const line of text.split('\n')) {
    const at = line.indexOf('=')
    if (at > 0) out[line.slice(0, at)] = line.slice(at + 1)
  }
  return out
}

export function gitName(fields) {
  const protocol = fields.protocol ?? ''
  const host = fields.host ?? ''
  if (!/^[a-z][a-z0-9+.-]*$/i.test(protocol) || !host) return null
  return `git:${protocol}://${host}`
}

function fail(message, code = 1) {
  process.stderr.write(`calmos: ${message}\n`)
  process.exit(code)
}

async function secret(args) {
  const [verb, name] = args
  if (verb === 'ls') {
    const reply = await ask({ op: 'ls' })
    if (!reply.ok) fail(reply.error)
    for (const n of reply.names) process.stdout.write(n + '\n')
    return
  }
  if (!name || !['get', 'set', 'rm'].includes(verb)) fail(USAGE, 2)
  if (verb === 'get') {
    const reply = await ask({ op: 'get', name, who: process.env.CALMOS_WHO || 'A command in Terminal' })
    if (!reply.ok) fail(reply.error)
    process.stdout.write(reply.value + (process.stdout.isTTY ? '\n' : ''))
  } else if (verb === 'set') {
    let value = process.stdin.isTTY ? await readHidden(`Secret for ${name}: `) : (await readStdin()).replace(/\r?\n$/, '')
    if (!value) fail('nothing to save')
    const reply = await ask({ op: 'set', name, value })
    value = ''
    if (!reply.ok) fail(reply.error)
  } else {
    const reply = await ask({ op: 'rm', name })
    if (!reply.ok) fail(reply.error)
  }
}

async function gitCredential(args) {
  const verb = args[0]
  const fields = parseGitInput(await readStdin())
  const name = gitName(fields)
  // Anything else stays with the next helper Git has.
  if (!name) return
  if (verb === 'get') {
    const reply = await ask({ op: 'get', name, who: `git for ${fields.host}` }).catch(() => null)
    if (!reply?.ok) return
    try {
      const saved = JSON.parse(reply.value)
      if (saved.username && !fields.username) process.stdout.write(`username=${saved.username}\n`)
      process.stdout.write(`password=${saved.password}\n`)
    } catch {
      // Not one Git saved.
    }
  } else if (verb === 'store') {
    if (!fields.password) return
    // Already saved: storing again would ask the phone to keep a new key after every push.
    const list = await ask({ op: 'ls' }).catch(() => null)
    if (list?.ok && list.names.includes(name)) return
    await ask({ op: 'set', name, value: JSON.stringify({ username: fields.username ?? '', password: fields.password }) }).catch(() => null)
  } else if (verb === 'erase') {
    await ask({ op: 'rm', name }).catch(() => null)
  }
}

async function main(argv) {
  const [command, ...rest] = argv
  if (command === 'secret') return secret(rest)
  if (command === 'git-credential') return gitCredential(rest)
  fail(USAGE, 2)
}

const run = (() => {
  try {
    return import.meta.url === pathToFileURL(realpathSync(process.argv[1])).href
  } catch {
    return false
  }
})()
if (run) {
  main(process.argv.slice(2)).catch((e) => fail(e.message))
}
