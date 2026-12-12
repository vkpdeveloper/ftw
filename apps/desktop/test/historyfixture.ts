// A made-up notification history for the history tests and scripts/history-bench.ts.
import type { Notif } from '../src/shared/protocol'

/** A small fixed-seed random, so every run builds the same history. */
export function seeded(seed = 42) {
  let s = seed >>> 0
  return () => {
    s = (s + 0x6d2b79f5) >>> 0
    let t = s
    t = Math.imul(t ^ (t >>> 15), t | 1)
    t ^= t + Math.imul(t ^ (t >>> 7), t | 61)
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296
  }
}

const APPS = [
  ['com.example.messages', 'Messages'],
  ['com.example.chat', 'Chat'],
  ['com.example.mail', 'Mail'],
  ['com.example.bank', 'Bank'],
  ['com.example.food', 'Food'],
  ['com.example.rides', 'Rides'],
  ['com.example.shop', 'Shop'],
  ['com.example.calendar', 'Calendar'],
  ['com.example.photos', 'Photos'],
  ['com.example.news', 'News'],
  ['com.example.team', 'Team'],
  ['com.example.travel', 'Travel'],
] as const

const NAMES = ['Priya', 'Aabha', 'Rahul', 'Ananya', 'Vikram', 'Meera', 'Arjun', 'Kavya', 'Rohan', 'Isha', 'Dev', 'Nisha', 'Sam', 'Alex', 'Jordan', 'Taylor', 'Mom', 'Dad', 'Neha', 'Karan']

const PHRASES = [
  'dinner tonight at eight?',
  'payment received for invoice',
  'your order has been delivered',
  'meeting tomorrow moved to 3 pm',
  'sent you a photo',
  'flight delayed by 40 minutes',
  'invoice due on friday',
  'weekend plans with the family',
  'restaurant booking confirmed for two',
  'call me when you are free',
  'the package is out for delivery',
  'reminder: pay the electricity bill',
  'new comment on your post',
  'happy birthday! have a great year',
  'can you send the report before lunch',
  'boarding starts at gate 12',
  'your ride is arriving in 3 minutes',
  'salary credited to your account',
  'weekly summary of your spending',
  'standup notes are ready to read',
]

const FILLER =
  'quick update about the project schedule budget review design launch draft feedback notes coffee lunch evening morning traffic weather cricket match movie tickets groceries delivery address pickup charger laptop phone battery office home school exam results doctor appointment pharmacy gym workout yoga trip hotel train station airport taxi bill rent deposit transfer receipt discount sale coupon newsletter podcast episode playlist album concert festival holiday diwali wedding party gift cake recipe kitchen garden plants dog walk vet'.split(
    ' ',
  )

/** [count] notifications from two phones, about a third of them conversations. */
export function syntheticHistory(count: number, seed = 7) {
  const random = seeded(seed)
  const pick = <T>(list: readonly T[]) => list[Math.floor(random() * list.length)]
  const phones = [
    { id: 'phone-a', name: 'Pixel' },
    { id: 'phone-b', name: 'Work phone' },
  ]
  const start = Date.parse('2025-01-01T00:00:00Z')
  const notifs: Notif[] = []
  for (let i = 0; i < count; i++) {
    const [pkg, appName] = pick(APPS)
    const words = Array.from({ length: 3 + Math.floor(random() * 10) }, () => pick(FILLER))
    // Order numbers and amounts make the word list grow like a real one.
    if (random() < 0.3) words.push(`#${Math.floor(random() * 1e7)}`)
    if (random() < 0.2) words.push(`rs ${Math.floor(random() * 1e5)}`)
    if (random() < 0.15) words.push(`${pick(FILLER)}${Math.floor(random() * 1000)}`)
    const text = `${pick(PHRASES)} ${words.join(' ')}`
    const time = start + i * 60_000
    const notif: Notif = {
      key: `0|${pkg}|${i}`,
      pkg,
      appName,
      title: pick(NAMES),
      text,
      time,
      canReply: false,
      actions: [],
      silent: false,
    }
    if (pkg === 'com.example.chat' && random() < 0.8) notif.messages = [{ sender: notif.title, text, time }]
    notifs.push(notif)
  }
  return { notifs, phones }
}
