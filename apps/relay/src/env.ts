import type { Room } from './room'

export interface Env {
  ROOM: DurableObjectNamespace<Room>
  /** Room -> the region its phone last listened in. */
  DIRECTORY: KVNamespace
  /** Signs tokens and seals sign-in state. Rotating it signs everyone out. */
  RELAY_SECRET?: string
  GOOGLE_CLIENT_ID?: string
  GOOGLE_CLIENT_SECRET?: string
}
