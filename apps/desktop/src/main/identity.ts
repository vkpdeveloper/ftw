import { safeStorage, app } from 'electron'
import { existsSync, readFileSync, writeFileSync, mkdirSync } from 'node:fs'
import { join } from 'node:path'
import { generateKeyPair, keyPairFromPrivate, type KeyPair } from '../core/noise'

/**
 * The desktop's static X25519 key. The private half is only ever written
 * encrypted by safeStorage (Keychain, DPAPI, Secret Service or KWallet).
 */
export function loadIdentity(): KeyPair | null {
  if (!safeStorage.isEncryptionAvailable()) return null
  // On Linux "basic_text" means no keyring: safeStorage would use a fixed key.
  if (process.platform === 'linux' && safeStorage.getSelectedStorageBackend() === 'basic_text') return null
  const file = join(app.getPath('userData'), 'identity.bin')
  if (existsSync(file)) {
    const privateKey = Buffer.from(safeStorage.decryptString(readFileSync(file)), 'base64')
    return keyPairFromPrivate(privateKey)
  }
  const pair = generateKeyPair()
  mkdirSync(app.getPath('userData'), { recursive: true })
  writeFileSync(file, safeStorage.encryptString(pair.privateKey.toString('base64')), { mode: 0o600 })
  return pair
}

export function keyUnavailableReason(): string {
  if (process.platform === 'linux') {
    return 'No keyring found. Install and unlock GNOME Keyring or KWallet, then open CalmOS again.'
  }
  return 'The system keychain is not available.'
}
