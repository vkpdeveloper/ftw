import { Refresh01Icon } from '@hugeicons/core-free-icons'
import { useCallback, useEffect, useRef, useState } from 'react'
import type { PhoneEntry, StorageRoot, StorageUse } from '../../../shared/protocol'
import { request, RequestError, useSnapshotPart } from '../../lib/calm'
import { bytesLabel } from '../../lib/format'
import { RoundButton, Segmented } from '../../ui/kit'

export type UsageTab = 'folders' | 'files'
export type UsageLoad = { state: 'off' | 'loading' } | { state: 'ready'; data: StorageUse } | { state: 'error'; message: string }

/** Counted once per folder and phone, and kept: the phone walks every file for it, so only Count again asks twice. */
const counted = new Map<string, StorageUse>()

/** [entries] left the folder for the Trash: the count follows without walking the phone again. Null when one was in a folder too small to be listed, so its share isn't known. */
function without(folder: string, use: StorageUse, entries: PhoneEntry[]): StorageUse | null {
  const known = (path: string) => use.items.some((item) => path === item.path || path.startsWith(`${item.path}/`))
  if (entries.some((e) => e.path.startsWith(`${folder}/`) && !known(e.path))) return null
  const under = (path: string) => entries.some((e) => path === e.path || path.startsWith(`${e.path}/`))
  let gone = 0
  const items = use.items.flatMap((item) => {
    if (under(item.path)) {
      gone += item.size
      return []
    }
    const inside = entries.filter((e) => e.path.startsWith(`${item.path}/`)).reduce((n, e) => n + e.size, 0)
    gone += inside
    return [inside ? { ...item, size: Math.max(0, item.size - inside) } : item]
  })
  return { ...use, items, biggest: use.biggest.filter((f) => !under(f.path)), total: use.total - gone, trash: use.trash + gone }
}

export function useUsage(path: string | null) {
  const phoneId = useSnapshotPart((s) => s.phone?.id ?? '')
  const key = path === null ? null : `${phoneId}\n${path}`
  const [, redraw] = useState(0)
  const [error, setError] = useState<{ key: string; message: string } | null>(null)
  const asking = useRef<string | null>(null)
  const count = useCallback(() => {
    if (key === null || path === null || asking.current === key) return
    asking.current = key
    counted.delete(key)
    setError(null)
    redraw((n) => n + 1)
    request('files.usage', { path })
      .then(
        (use) => void counted.set(key, use),
        (e: unknown) => setError({ key, message: e instanceof RequestError ? e.message : 'The phone did not answer' }),
      )
      .finally(() => {
        if (asking.current === key) asking.current = null
        redraw((n) => n + 1)
      })
  }, [key, path])
  useEffect(() => {
    if (key !== null && !counted.has(key)) count()
  }, [key, count])
  const removed = useCallback(
    (entries: PhoneEntry[]) => {
      for (const [k, use] of [...counted]) {
        const [phone, folder] = k.split('\n')
        if (phone !== phoneId) continue
        const left = without(folder, use, entries)
        if (left) counted.set(k, left)
        else counted.delete(k)
      }
      if (key !== null && !counted.has(key)) count()
      redraw((n) => n + 1)
    },
    [phoneId, key, count],
  )
  /** What was counted no longer holds, and by how much isn't known. */
  const forget = useCallback(() => {
    counted.clear()
    count()
  }, [count])
  const data = key === null ? undefined : counted.get(key)
  const load: UsageLoad = key === null ? { state: 'off' } : data ? { state: 'ready', data } : error?.key === key ? { state: 'error', message: error.message } : { state: 'loading' }
  return { load, count, removed, forget }
}

const SHADES = ['bg-ink/85', 'bg-ink/60', 'bg-ink/45', 'bg-ink/30']

/** The bar over the list: the biggest folders, the Trash, apps and Android, and what is free. A folder's own page has only its folders. */
export function StorageHead({ root, use, tab, onTab, onCount }: { root: StorageRoot | null; use: StorageUse; tab: UsageTab; onTab: (tab: UsageTab) => void; onCount: () => void }) {
  const whole = root ? root.total : Math.max(1, use.total)
  const top = use.items.filter((i) => i.size > whole * 0.004).slice(0, 4)
  const rest = use.total - top.reduce((n, i) => n + i.size, 0)
  // Only right for a full count: what a short one missed would be put down to apps.
  const system = root && !use.partial ? Math.max(0, root.total - root.free - use.total - use.trash) : 0
  const parts = [
    ...top.map((item, i) => ({ name: item.name, size: item.size, shade: SHADES[i] })),
    { name: 'Other files', size: rest, shade: 'bg-ink/20' },
    ...(root ? [{ name: 'Trash', size: use.trash, shade: 'bg-[#ff6b5e]/80' }, { name: 'Apps and Android', size: system, shade: 'bg-[repeating-linear-gradient(135deg,color-mix(in_srgb,var(--ink)_34%,transparent)_0_2px,transparent_2px_5px)]' }] : []),
  ].filter((p) => p.size > 0)
  return (
    <div className="px-3 pb-4 pt-4">
      <div className="flex items-center justify-between gap-4 pb-4">
        <div className="min-w-0">
          <div className="display text-[26px] leading-tight">{bytesLabel(root ? root.total - root.free : use.total)}</div>
          <div className="pt-0.5 text-[12.5px] text-muted">
            {root ? `used of ${bytesLabel(root.total)}, ${bytesLabel(root.free)} free` : 'in this folder'}
            {use.partial ? '. The phone ran out of time, so there is more than this' : ''}
          </div>
        </div>
        <div className="flex shrink-0 items-center gap-2">
          <div className="w-[230px]">
            <Segmented label="Show" value={tab} onChange={onTab} options={[{ value: 'folders', label: 'Folders' }, { value: 'files', label: 'Biggest files' }]} />
          </div>
          <RoundButton icon={Refresh01Icon} label="Count again" size={36} onClick={onCount} />
        </div>
      </div>
      <div className="flex h-3 gap-[2px] overflow-hidden rounded-full bg-ink/[0.07]" role="img" aria-label={parts.map((p) => `${p.name} ${bytesLabel(p.size)}`).join(', ')}>
        {parts.map((p) => (
          <span key={p.name} title={`${p.name}, ${bytesLabel(p.size)}`} className={`h-full min-w-[3px] ${p.shade}`} style={{ width: `${(p.size / whole) * 100}%` }} />
        ))}
      </div>
      <div className="flex flex-wrap gap-x-5 gap-y-1.5 pt-3 text-[12px]">
        {parts.map((p) => (
          <span key={p.name} className="flex items-center gap-2">
            <span className={`h-2.5 w-2.5 rounded-full ${p.shade}`} />
            {p.name}
            <span className="tabular-nums text-muted">{bytesLabel(p.size)}</span>
          </span>
        ))}
      </div>
    </div>
  )
}
