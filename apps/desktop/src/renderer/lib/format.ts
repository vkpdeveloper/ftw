/** Electron accelerator to the way each system writes shortcuts. */
export function shortcutLabel(accelerator: string, os: string): string {
  const parts = accelerator.split('+')
  if (os === 'darwin') {
    const mac: Record<string, string> = { CommandOrControl: '⌘', Command: '⌘', Cmd: '⌘', Control: '⌃', Ctrl: '⌃', Alt: '⌥', Option: '⌥', Shift: '⇧' }
    return parts.map((p) => mac[p] ?? p).join('')
  }
  return parts.map((p) => (p === 'CommandOrControl' ? 'Ctrl' : p)).join('+')
}

export function minutesLabel(minutes: number): string {
  if (minutes < 60) return `${minutes} min`
  const h = Math.floor(minutes / 60)
  const m = minutes % 60
  return m ? `${h} h ${m} min` : `${h} h`
}

export function bytesLabel(bytes: number): string {
  if (bytes < 1024) return `${bytes} B`
  if (bytes < 1024 * 1024) return `${Math.round(bytes / 1024)} KB`
  if (bytes < 1024 ** 3) return `${(bytes / 1024 / 1024).toFixed(1)} MB`
  return `${(bytes / 1024 ** 3).toFixed(2)} GB`
}

export const pathLabel = (path: 'lan' | 'tailscale' | null | undefined) =>
  path === 'tailscale' ? 'Tailscale' : path === 'lan' ? 'Same Wi-Fi' : 'Not connected'
