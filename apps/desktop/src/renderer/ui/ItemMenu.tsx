import { useEffect, useState } from 'react'
import type { OpenWithApp, PhoneItem } from '../../shared/bridge'
import { itemUrl, type Preview } from '../../shared/items'
import { calm, useSnapshotPart } from '../lib/calm'
import { useSaveLabel } from '../lib/savefolder'
import { ContextMenuItem, ContextMenuSeparator, ContextMenuSub, ContextMenuSubContent, ContextMenuSubTrigger } from './ContextMenu'
import { useToast } from './kit'

/** What a menu can do with phone items, each with its toast. */
export function useItemActions() {
  const toast = useToast()
  const folder = useSaveLabel()
  return {
    open: async (items: PhoneItem[]) => {
      toast(items.length === 1 ? `Opening ${items[0].name}` : `Opening ${items.length} files`)
      const opened = await Promise.all(items.map((item) => calm.invoke('itemOpen', item)))
      if (opened.includes(false)) toast(items.length === 1 ? 'Could not open that' : 'Some did not open')
    },
    openWith: async (item: PhoneItem, appId: string | null) => {
      if (!(await calm.invoke('itemOpenWith', item, appId))) toast('Could not open that')
    },
    save: async (item: PhoneItem) => toast((await calm.invoke('itemSave', item)) ? `Saved to ${folder}` : 'Could not save that'),
    copyImage: async (item: PhoneItem) => toast((await calm.invoke('itemCopyImage', item)) ? 'Image copied' : 'Could not copy that image'),
    copyFiles: async (items: PhoneItem[]) => {
      if (items.length > 1) toast(`Getting ${items.length} files`)
      const ok = await calm.invoke('itemCopyFiles', items)
      toast(ok ? (items.length === 1 ? 'Copied, paste it in a folder' : `Copied ${items.length} files`) : 'Could not copy that')
    },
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
        {apps === null ? <div className="flex h-9 items-center px-3 text-ink/45">Finding apps</div> : null}
        {apps && !apps.length && !other ? <div className="flex h-9 items-center px-3 text-ink/45">No apps found</div> : null}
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
export function ItemMenuItems({ item, preview, onDelete }: { item: PhoneItem; preview: Preview; onDelete?: () => void }) {
  const actions = useItemActions()
  const canCopyFiles = useCanCopyFiles()
  const folder = useSaveLabel()
  return (
    <>
      <ContextMenuItem onSelect={() => void actions.open([item])}>Open on computer</ContextMenuItem>
      <OpenWithMenu item={item} />
      <ContextMenuSeparator />
      <ContextMenuItem onSelect={() => void actions.save(item)}>Save to {folder}</ContextMenuItem>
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
