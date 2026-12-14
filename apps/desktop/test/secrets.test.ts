import { describe, expect, test } from 'bun:test'
import { execFileSync, spawn, spawnSync } from 'node:child_process'
import { generateKeyPairSync, randomBytes, sign } from 'node:crypto'
import { mkdtempSync, rmSync, writeFileSync } from 'node:fs'
import { createServer } from 'node:net'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import {
  agentFailure,
  agentIdentities,
  agentSignature,
  AGENT,
  chooseApprover,
  gitCredentialName,
  newSecretId,
  parseSecretLine,
  parseSignRequest,
  secretPayload,
  splitAgentMessages,
  sshKeyBlob,
  sshPublicLine,
  userauthUser,
} from '../src/main/secretscore'
import { openPassword, sealPassword, verifySignature } from '../src/main/unlockcore'

const phone = generateKeyPairSync('ec', { namedCurve: 'prime256v1' })
const spki = phone.publicKey.export({ format: 'der', type: 'spki' }).toString('base64')
const nonce = randomBytes(32).toString('base64')

function sshString(data: Buffer | string): Buffer {
  const body = typeof data === 'string' ? Buffer.from(data) : data
  const n = Buffer.alloc(4)
  n.writeUInt32BE(body.length)
  return Buffer.concat([n, body])
}

describe('secrets', () => {
  test('the payload is byte for byte what the phone signs (LinkSecrets.secretPayload)', () => {
    expect(secretPayload(nonce, '0123456789abcdef', 'git-github').toString()).toBe(`calmos-secret-v1\n${nonce}\n0123456789abcdef\ngit-github`)
  })

  test("a secret's id is random and fits the phone's rule for ids", () => {
    const a = newSecretId()
    expect(a).toMatch(/^[A-Za-z0-9_-]{8,64}$/)
    expect(newSecretId()).not.toBe(a)
  })

  test('a sealed secret opens with its K and the phone signature checks out', () => {
    const { k, sealed } = sealPassword('ghp_example-token')
    expect(openPassword(k, sealed)).toBe('ghp_example-token')
    const payload = secretPayload(nonce, 'abcd', 's_1234567890')
    const sig = sign('sha256', payload, phone.privateKey).toString('base64')
    expect(verifySignature(spki, payload, sig)).toBe(true)
    expect(verifySignature(spki, secretPayload(nonce, 'abcd', 's_other_one'), sig)).toBe(false)
  })

  test('the socket takes only well-formed requests', () => {
    expect(parseSecretLine('{"op":"ls"}')).toEqual({ op: 'ls' })
    expect(parseSecretLine('{"op":"get","name":"github","who":"git"}')).toEqual({ op: 'get', name: 'github', who: 'git' })
    expect(parseSecretLine('{"op":"set","name":"github","value":"x"}')).toEqual({ op: 'set', name: 'github', value: 'x' })
    expect(parseSecretLine('{"op":"rm","name":"github"}')).toEqual({ op: 'rm', name: 'github' })
    expect(parseSecretLine('{"op":"set","name":"github","value":""}')).toBeNull()
    expect(parseSecretLine('{"op":"get","name":"bad\\nname"}')).toBeNull()
    expect(parseSecretLine('{"op":"get","name":""}')).toBeNull()
    expect(parseSecretLine('{"op":"dump"}')).toBeNull()
    expect(parseSecretLine('not json')).toBeNull()
  })

  test('Git credentials are kept per protocol and host', () => {
    expect(gitCredentialName('https', 'github.com')).toBe('git:https://github.com')
    expect(gitCredentialName('https', '')).toBeNull()
    expect(gitCredentialName('ht tps', 'github.com')).toBeNull()
  })

  test('the approver: phone, Touch ID, or the phone when connected and Touch ID otherwise', () => {
    expect(chooseApprover('phone', true, true)).toBe('phone')
    expect(chooseApprover('phone', false, true)).toBeNull()
    expect(chooseApprover('touchid', true, true)).toBe('touchid')
    expect(chooseApprover('touchid', true, false)).toBeNull()
    expect(chooseApprover('either', true, true)).toBe('phone')
    expect(chooseApprover('either', false, true)).toBe('touchid')
    expect(chooseApprover('either', false, false)).toBeNull()
  })
})

describe('the SSH agent', () => {
  test("the phone's key becomes an ecdsa-sha2-nistp256 public key", () => {
    const line = sshPublicLine(spki, 'calmos-pixel')!
    expect(line).toMatch(/^ecdsa-sha2-nistp256 AAAAE2VjZHNhLXNoYTItbmlzdHAyNTYAAAAIbmlzdHAyNTYAAABB[A-Za-z0-9+/=]+ calmos-pixel$/)
    const rsa = generateKeyPairSync('rsa', { modulusLength: 1024 }).publicKey.export({ format: 'der', type: 'spki' }).toString('base64')
    expect(sshKeyBlob(rsa)).toBeNull()
    expect(sshKeyBlob('not a key')).toBeNull()
  })

  test('messages are split on their length and too-long ones refused', () => {
    const one = Buffer.from([0, 0, 0, 1, AGENT.REQUEST_IDENTITIES])
    const split = splitAgentMessages(Buffer.concat([one, one, Buffer.from([0, 0])]))!
    expect(split.messages.length).toBe(2)
    expect(split.rest.length).toBe(2)
    expect(splitAgentMessages(Buffer.from([0, 1, 0, 0, 1]))).toBeNull()
    expect(agentFailure()).toEqual(Buffer.from([0, 0, 0, 1, AGENT.FAILURE]))
    expect(agentIdentities(null, 'x')).toEqual(Buffer.from([0, 0, 0, 5, AGENT.IDENTITIES_ANSWER, 0, 0, 0, 0]))
  })

  test('a sign request and its userauth user are read', () => {
    const blob = sshKeyBlob(spki)!
    const data = Buffer.concat([sshString(randomBytes(32)), Buffer.from([50]), sshString('git'), sshString('ssh-connection'), sshString('publickey')])
    const message = Buffer.concat([Buffer.from([AGENT.SIGN_REQUEST]), sshString(blob), sshString(data), Buffer.alloc(4)])
    const ask = parseSignRequest(message)!
    expect(ask.blob.equals(blob)).toBe(true)
    expect(userauthUser(ask.data)).toBe('git')
    expect(userauthUser(Buffer.from('nonsense'))).toBe('')
    expect(parseSignRequest(Buffer.from([AGENT.SIGN_REQUEST, 0, 0, 0, 9]))).toBeNull()
  })

  test('DER signatures become SSH ones, including r and s that need a leading zero', () => {
    for (let i = 0; i < 20; i++) {
      const der = sign('sha256', randomBytes(16), phone.privateKey)
      const frame = agentSignature(der)!
      expect(frame[4]).toBe(AGENT.SIGN_RESPONSE)
    }
    expect(agentSignature(Buffer.from([0x30, 0x02, 0x02, 0x00]))).toBeNull()
  })

  // The whole agent, as OpenSSH sees it: ssh-keygen signs through it, then checks the signature.
  // The agent is a Unix socket, on macOS and Linux only (PhoneSecrets.supported); Windows OpenSSH talks to a named pipe.
  const sshKeygen = process.platform !== 'win32' && !spawnSync('ssh-keygen', ['-?']).error
  test.skipIf(!sshKeygen)('ssh-keygen signs through the agent and the signature verifies', async () => {
    const dir = mkdtempSync(join(tmpdir(), 'calmos-ssh-'))
    const sock = join(dir, 'agent.sock')
    const blob = sshKeyBlob(spki)!
    const server = createServer((socket) => {
      let buffer: Buffer = Buffer.alloc(0)
      socket.on('data', (data: Buffer) => {
        buffer = Buffer.concat([buffer, data])
        const split = splitAgentMessages(buffer)!
        buffer = split.rest
        for (const m of split.messages) {
          if (m[0] === AGENT.REQUEST_IDENTITIES) socket.write(agentIdentities(blob, 'test'))
          else {
            const ask = parseSignRequest(m)
            // The phone: SHA256withECDSA over the data, DER out.
            socket.write(ask && ask.blob.equals(blob) ? agentSignature(sign('sha256', ask.data, phone.privateKey))! : agentFailure())
          }
        }
      })
    })
    await new Promise<void>((resolve) => server.listen(sock, resolve))
    try {
      const pub = join(dir, 'phone.pub')
      writeFileSync(pub, sshPublicLine(spki, 'phone') + '\n')
      const file = join(dir, 'message')
      writeFileSync(file, 'hello from the phone')
      const env = { ...process.env, SSH_AUTH_SOCK: sock }
      const signed = await new Promise<number>((resolve) => {
        const child = spawn('ssh-keygen', ['-Y', 'sign', '-n', 'file', '-f', pub, file], { env, stdio: 'ignore' })
        child.on('exit', (code: number) => resolve(code))
      })
      expect(signed).toBe(0)
      writeFileSync(join(dir, 'allowed'), `phone@calmos ${sshPublicLine(spki, '')!.trim()}\n`)
      const out = execFileSync('ssh-keygen', ['-Y', 'verify', '-f', join(dir, 'allowed'), '-I', 'phone@calmos', '-n', 'file', '-s', file + '.sig'], {
        input: 'hello from the phone',
      }).toString()
      expect(out).toContain('Good')
    } finally {
      server.close()
      rmSync(dir, { recursive: true, force: true })
    }
  })
})
