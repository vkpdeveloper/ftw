import { expect, test } from 'bun:test'
import { OLD_SECRET_FILES, oldSecretSockets, withoutRetiredSettings } from '../src/main/oldsecrets'

test('the retired Passwords and SSH keys settings leave settings.json, the rest stays', () => {
  const saved = { unlockWithPhone: true, sudoWithPhone: true, unlockAskFirst: false, secretsWithPhone: true, secretApprover: 'either', sshWithPhone: true }
  expect(withoutRetiredSettings(saved) as object).toEqual({ unlockWithPhone: true, sudoWithPhone: true, unlockAskFirst: false })
  expect(saved.secretsWithPhone).toBe(true)
})

test('the old sockets are where the feature opened them', () => {
  expect(oldSecretSockets('darwin', '/Users/v', 501)).toEqual([
    '/Users/v/Library/Application Support/CalmOS/calmos-secret.sock',
    '/Users/v/Library/Application Support/CalmOS/calmos-ssh.sock',
  ])
  expect(oldSecretSockets('linux', '/home/v', 1000)).toEqual(['/run/user/1000/calmos-secret.sock', '/run/user/1000/calmos-ssh.sock'])
})

test('the sealed secrets go, with a copy a save cut short left behind', () => {
  expect([...OLD_SECRET_FILES]).toEqual(['secrets.json', 'secrets.json.tmp'])
})
