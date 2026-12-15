import type { Account } from './account'
import type { Room } from './room'

export interface Env {
  ACCOUNT: DurableObjectNamespace<Account>
  ROOM: DurableObjectNamespace<Room>
  /** Signs tokens and seals sign-in state. Rotating it signs everyone out. */
  RELAY_SECRET?: string
  GOOGLE_CLIENT_ID?: string
  GOOGLE_CLIENT_SECRET?: string
  /**
   * Where Google sends the browser back to: the address its OAuth client lists.
   * Devices reach the relay through pages.dev, but sign-in keeps this one.
   */
  SIGN_IN_ORIGIN?: string
}
