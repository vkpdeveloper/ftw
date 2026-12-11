// Usage stats vocabulary shared by the main process and the renderer. Only
// these ids ever leave the computer; see main/analytics.ts for the rules.
import type { View } from './bridge'

const VIEWS: Record<View, true> = {
  home: true,
  notifications: true,
  messages: true,
  calls: true,
  photos: true,
  files: true,
  apps: true,
  lists: true,
  chats: true,
  time: true,
  settings: true,
}

/** A view opened, or one thing done in CalmOS. */
export const FEATURES = [
  ...(Object.keys(VIEWS) as View[]),
  'ask_bar',
  'assistant_ask',
  'chat_send',
  'screen_mirror',
  'camera_photo',
  'camera_scan',
  'camera_live',
  'banner_open',
  'banner_reply',
  'banner_action',
  'notif_reply',
  'notif_action',
  'notif_open_phone',
  'notif_open_here',
  'sms_send',
  'call_dial',
  'call_answer',
  'call_decline',
  'photo_get',
  'file_get',
  'file_put',
  'app_open',
  'find_phone',
  'clipboard_sync',
  'receive_file',
  'receive_link',
  'send_files',
  'send_text',
  'otp_copy',
  'cache_clear',
  'shortcut_changed',
  'deep_start',
  'banners_pause',
  'text_back',
] as const
export type UsageFeature = (typeof FEATURES)[number]

/** Where it was reached from: a window, the tray, the global shortcut, the other device, or a file manager or browser menu. */
export const SOURCES = ['main', 'bar', 'call', 'mirror', 'camera', 'banner', 'tray', 'shortcut', 'phone', 'computer', 'drop', 'menu'] as const
export type UsageSource = (typeof SOURCES)[number]

export const isFeature = (value: unknown): value is UsageFeature => (FEATURES as readonly unknown[]).includes(value)
export const isSource = (value: unknown): value is UsageSource => (SOURCES as readonly unknown[]).includes(value)
