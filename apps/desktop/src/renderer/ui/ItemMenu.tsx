import { useEffect, useState } from 'react'
import type { OpenWithApp, PhoneItem } from '../../shared/bridge'
import { itemUrl, type Preview } from '../../shared/items'
import { calm, useSnapshotPart } from '../lib/calm'
import { useSaveLabel } from '../lib/savefolder'
import { ContextMenuItem, ContextMenuSeparator, ContextMenuSub, ContextMenuSubContent, ContextMenuSubTrigger } from './ContextMenu'

/** What a menu can do with phone items. The pill above the dock shows how each goes and ends (WorkPill). */
export function useItemActions() {
  return {
    open: (items: PhoneItem[]) => Promise.all(items.map((item) => calm.invoke('itemOpen', item))),
    openWith: (item: PhoneItem, appId: string | null) => calm.invoke('itemOpenWith', item, appId),
    save: (item: PhoneItem) => void calm.invoke('itemSave', item),
    copyImage: (item: PhoneItem) => calm.invoke('itemCopyImage', item),
    copyFiles: (items: PhoneItem[]) => calm.invoke('itemCopyFiles', items),
  }
}

/** Copying files needs the system clipboard to take them, which Windows does not here. */
export const useCanCopyFiles = () => useSnapshotPart((s) => s.os) !== 'win32'

/** The Open with submenu: the computer's apps for this item, default first, then Other. */
export function OpenWithMenu({ item }: { item: PhoneItem }) {
  const os = useSnapshotPart((s) => s.os)
  const actions = useItemActions()
  const [apps, setApps] = useState<OpenWithApp[] | null>(null)
  // Same item, same list: the url names it, while the object is rebuilt every render.
  const key = itemUrl(item)
  useEffect(() => {
    let alive = true
    setApps(null)
    void calm.invoke('itemApps', item).then((list) => alive && setApps(list))
    return () => {
      alive = false
    }
  }, [key])

  const other = os !== 'linux'
  const first = apps?.filter((a) => a.isDefault) ?? []
  const rest = apps?.filter((a) => !a.isDefault) ?? []
  const appRow = (app: OpenWithApp) => (
    <ContextMenuItem
      key={app.id}
      onSelect={() => void actions.openWith(item, app.id)}
      leading={app.icon ? <img src={app.icon} alt="" className="h-[18px] w-[18px] shrink-0" /> : null}
    >
      {app.isDefault ? `${app.name} (default)` : app.name}
    </ContextMenuItem>
  )
  return (
    <ContextMenuSub>
      <ContextMenuSubTrigger>Open with</ContextMenuSubTrigger>
      <ContextMenuSubContent>
        {apps === null ? <div className="flex h-9 items-center px-3 text-muted">Finding apps</div> : null}
        {apps && !apps.length && !other ? <div className="flex h-9 items-center px-3 text-muted">No apps found</div> : null}
        {first.map(appRow)}
        {first.length && rest.length ? <ContextMenuSeparator /> : null}
        {rest.map(appRow)}
        {other ? (
          <>
            {apps?.length ? <ContextMenuSeparator /> : null}
            <ContextMenuItem onSelect={() => void actions.openWith(item, null)}>Other…</ContextMenuItem>
          </>
        ) : null}
      </ContextMenuSubContent>
    </ContextMenuSub>
  )
}

/** The menu for one photo or file: open, open with, save, copy, and delete when the view can. */
export function ItemMenuItems({ item, preview, onSave, onDelete }: { item: PhoneItem; preview: Preview; onSave?: () => void; onDelete?: () => void }) {
  const actions = useItemActions()
  const canCopyFiles = useCanCopyFiles()
  const folder = useSaveLabel()
  return (
    <>
      <ContextMenuItem onSelect={() => void actions.open([item])}>Open on computer</ContextMenuItem>
      <OpenWithMenu item={item} />
      <ContextMenuSeparator />
      <ContextMenuItem onSelect={onSave ?? (() => actions.save(item))}>Save to {folder}</ContextMenuItem>
      {preview === 'image' ? (
        <ContextMenuItem onSelect={() => void actions.copyImage(item)}>Copy image</ContextMenuItem>
      ) : canCopyFiles ? (
        <ContextMenuItem onSelect={() => void actions.copyFiles([item])}>Copy</ContextMenuItem>
      ) : null}
      {onDelete ? (
        <>
          <ContextMenuSeparator />
          <ContextMenuItem onSelect={onDelete}>Delete</ContextMenuItem>
        </>
      ) : null}
    </>
  )
}
