import type { Room } from './room'

export interface Env {
  ROOM: DurableObjectNamespace<Room>
  /** Room -> the region its phone last listened in. */
  DIRECTORY: KVNamespace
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
