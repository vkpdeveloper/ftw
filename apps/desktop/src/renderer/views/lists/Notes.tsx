import { Add01Icon, Delete02Icon, Tick02Icon } from '@hugeicons/core-free-icons'
import { AnimatePresence } from 'motion/react'
import { useMemo, useState } from 'react'
import type { SyncItem } from '../../../shared/protocol'
import { Empty, Group, PillField, RoundButton, Rise, Row, Sheet } from '../../ui/kit'
import { num, SheetAction, str, useLeaving, useNotice, useSync } from './common'

const when = (time: number) => new Date(time).toLocaleString([], { day: 'numeric', month: 'short', hour: 'numeric', minute: '2-digit' })

/** The notes folder on the phone, newest first. Click a note to edit or delete it. */
export function NotesList({ items, editable }: { items: SyncItem[]; editable: boolean }) {
  const { upsert, remove, fail } = useSync('notes')
  const notice = useNotice()
  const { leaving, add: leave, back } = useLeaving(useMemo(() => items.map((n) => n.id), [items]))
  const [draft, setDraft] = useState('')
  const [open, setOpen] = useState<SyncItem | null>(null)
  const notes = items.filter((n) => !leaving.has(n.id)).sort((a, b) => (num(b, 'updated') ?? 0) - (num(a, 'updated') ?? 0))

  const add = () => {
    const text = draft.trim()
    if (!text) return
    setDraft('')
    upsert({ text }).catch((error) => {
      setDraft(text)
      fail(error)
    })
  }
  const del = (note: SyncItem) => {
    const text = str(note, 'text') ?? ''
    leave(note.id)
    remove(note.id)
      .then(() => notice('Note deleted', { label: 'Undo', run: () => void upsert({ text }).catch(fail) }))
      .catch((error) => {
        back(note.id)
        fail(error)
      })
  }

  return (
    <div>
      {editable ? (
        <div className="pt-2">
          <PillField
            value={draft}
            onChange={setDraft}
            onSubmit={add}
            placeholder="Write a note"
            trailing={<RoundButton icon={Add01Icon} label="Add" size={38} active={!!draft.trim()} onClick={add} />}
          />
        </div>
      ) : null}
      {!notes.length ? (
        <Empty title="No notes yet" />
      ) : (
        <Group>
          <AnimatePresence initial={false}>
            {notes.map((note, index) => (
              <Rise key={note.id} index={index}>
                <Row
                  title={<span className="line-clamp-2 whitespace-pre-wrap break-words">{str(note, 'text')}</span>}
                  sub={num(note, 'updated') ? when(num(note, 'updated')!) : undefined}
                  onClick={editable ? () => setOpen(note) : undefined}
                />
              </Rise>
            ))}
          </AnimatePresence>
        </Group>
      )}
      <NoteSheet
        note={open}
        onClose={() => setOpen(null)}
        onSave={(note, text) => upsert({ id: note.id, text }).catch(fail)}
        onDelete={(note) => {
          setOpen(null)
          del(note)
        }}
      />
    </div>
  )
}

function NoteSheet({
  note,
  onClose,
  onSave,
  onDelete,
}: {
  note: SyncItem | null
  onClose: () => void
  onSave: (note: SyncItem, text: string) => void
  onDelete: (note: SyncItem) => void
}) {
  const [text, setText] = useState('')
  const [shownFor, setShownFor] = useState<string | null>(null)
  if (note && shownFor !== note.id) {
    setShownFor(note.id)
    setText(str(note, 'text') ?? '')
  }
  const original = note ? (str(note, 'text') ?? '') : ''
  const changed = !!text.trim() && text.trimEnd() !== original
  const close = () => {
    setShownFor(null)
    onClose()
  }
  const save = () => {
    if (note && changed) onSave(note, text.trimEnd())
    close()
  }
  return (
    <Sheet open={!!note} onClose={close}>
      {note ? (
        <div className="flex flex-col gap-2 pb-2">
          <textarea
            autoFocus
            value={text}
            onChange={(e) => setText(e.target.value)}
            onKeyDown={(e) => (e.metaKey || e.ctrlKey) && e.key === 'Enter' && save()}
            rows={6}
            className="selectable w-full resize-none rounded-[20px] bg-surface px-5 py-4 text-[15px] leading-relaxed outline-none focus:bg-surface-strong liquid:glass-rim"
          />
          <div className="flex items-center justify-between">
            <div className="w-56">
              <SheetAction icon={Delete02Icon} label="Delete" onClick={() => onDelete(note)} />
            </div>
            <RoundButton icon={Tick02Icon} label="Save" active={changed} onClick={save} />
          </div>
        </div>
      ) : null}
    </Sheet>
  )
}
