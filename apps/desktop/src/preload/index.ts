import { contextBridge, ipcRenderer, webUtils } from 'electron'
import type { CalmBridge, PushEvent, Snapshot } from '../shared/bridge'

const kindArg = process.argv.find((a) => a.startsWith('--calmos-window='))
const windowKind = (kindArg?.split('=')[1] ?? 'main') as CalmBridge['windowKind']

const bridge: CalmBridge = {
  invoke: ((name: string, ...args: unknown[]) => ipcRenderer.invoke('action', name, args)) as CalmBridge['invoke'],
  onState(listener) {
    const handler = (_: unknown, snapshot: Snapshot) => listener(snapshot)
    ipcRenderer.on('state', handler)
    listener(ipcRenderer.sendSync('snapshot') as Snapshot)
    return () => ipcRenderer.off('state', handler)
  },
  onPush(listener) {
    const handler = (_: unknown, event: PushEvent) => listener(event)
    ipcRenderer.on('push', handler)
    return () => ipcRenderer.off('push', handler)
  },
  pathForFile: (file) => webUtils.getPathForFile(file),
  windowKind,
}

contextBridge.exposeInMainWorld('calm', bridge)
