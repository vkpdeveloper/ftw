import type { SmsMessage, SmsThread } from '../../shared/protocol'

/** Phones format the same number many ways (+91 98000 00011, 9800000011), so compare the last 10 digits. */
export const sameNumber = (a: string, b: string) => a.replace(/\D/g, '').slice(-10) === b.replace(/\D/g, '').slice(-10)

/** Everyone in a thread, as names where the phone knows them. */
export function threadPeople(thread: Pick<SmsThread, 'address' | 'name' | 'addresses' | 'names'>): string[] {
  const addresses = thread.addresses?.length ? thread.addresses : [thread.address]
  if (addresses.length === 1) return [thread.name || addresses[0]]
  return addresses.map((address, i) => thread.names?.[i] || address)
}

/** "Asha, Ben and 3 others" for a group, the name or number otherwise. */
export function threadTitle(thread: Pick<SmsThread, 'address' | 'name' | 'addresses' | 'names'>): string {
  const people = threadPeople(thread)
  if (people.length <= 3) return people.join(', ')
  return `${people.slice(0, 2).join(', ')} and ${people.length - 2} others`
}

/** Numbers typed into the To field, split on commas and semicolons. */
export const splitAddresses = (text: string) =>
  text
    .split(/[,;]/)
    .map((part) => part.trim())
    .filter(Boolean)

/** A message's sender in a group conversation, where each incoming text needs a name. */
export const senderOf = (message: Pick<SmsMessage, 'address' | 'name'>) => message.name || message.address

/** Picture texts the phone can send: the ones it can shrink to fit, plus small files it sends as they are. */
export const PICTURE_TYPES = ['.jpg', '.jpeg', '.png', '.gif', '.webp', '.heic', '.heif']
export const isPicture = (path: string) => PICTURE_TYPES.some((ext) => path.toLowerCase().endsWith(ext))

/** At most this many attachments in one picture text, as the phone allows. */
export const MAX_ATTACHMENTS = 10
