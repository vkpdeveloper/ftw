import { ArrowDown01Icon, Search01Icon } from '@hugeicons/core-free-icons'
import { AnimatePresence, motion } from 'motion/react'
import { useState } from 'react'
import type { AppShortcut, PhoneApp } from '../../shared/protocol'
import { request, useHasFeature, useRequest, useSnapshotPart } from '../lib/calm'
import { usePhoneFail } from '../lib/fail'
import { AwayNote, Empty, GroupLabel, Icon, Page, PhoneImage, PillField, Skeleton, softSpring, useToast } from '../ui/kit'

/** Apps opened from this computer, newest first, per phone. A convenience, so a cleared store just empties it. */
const RECENT_KEY = 'apps.recent'
const RECENT_SHOWN = 3

function readAll(): Record<string, string[]> {
  try {
    return JSON.parse(localStorage.getItem(RECENT_KEY) ?? '{}') as Record<string, string[]>
  } catch {
    return {}
  }
}

const readRecent = (phoneId: string) => readAll()[phoneId] ?? []

function keepRecent(phoneId: string, pkg: string): string[] {
  const all = readAll()
  const next = [pkg, ...(all[phoneId] ?? []).filter((p) => p !== pkg)].slice(0, 10)
  try {
    localStorage.setItem(RECENT_KEY, JSON.stringify({ ...all, [phoneId]: next }))
  } catch {
    // Storage is off; Recent still updates for this visit.
  }
  return next
}

export function Apps() {
  const connected = useSnapshotPart((s) => !!s.phone?.connected)
  const phoneId = useSnapshotPart((s) => s.phone?.id ?? '')
  const has = useHasFeature('apps')
  const away = !connected
  // Away, the last copy still shows; the phone is asked again when it is back.
  const [apps] = useRequest('apps.list', has || away ? {} : null)
  const [query, setQuery] = useState('')
  const [recentPkgs, setRecentPkgs] = useState(() => readRecent(phoneId))
  const opened = (pkg: string) => setRecentPkgs(keepRecent(phoneId, pkg))
  if (away && apps.state !== 'ready') return <Page title="Apps"><AwayNote /></Page>
  if (!has && !away) {
    return (
      <Page title="Apps">
        <Empty title="Opening apps is off on the phone" body="To open apps from here, turn on Open apps for this computer in CalmOS on the phone: Settings > Computers, then tap this computer." />
      </Page>
    )
  }
  if (apps.state === 'error') return <Page title="Apps"><Empty title="Could not load apps" body={apps.message} /></Page>
  const q = query.trim().toLowerCase()
  const list = apps.state === 'ready' ? [...apps.data.apps].sort((a, b) => a.label.localeCompare(b.label)) : []
  const shown = q ? list.filter((a) => a.label.toLowerCase().includes(q)) : list
  const recent = q ? [] : recentPkgs.flatMap((pkg) => list.find((a) => a.pkg === pkg) ?? []).slice(0, RECENT_SHOWN)
  return (
    <Page title="Apps">
      {away ? <AwayNote /> : null}
      <div className="pb-1 pt-1">
        <PillField icon={Search01Icon} value={query} onChange={setQuery} placeholder="Open an app on the phone" autoFocus find />
      </div>
      {apps.state === 'loading' ? <Skeleton /> : null}
      {apps.state === 'ready' && !shown.length ? <Empty title="No matches" /> : null}
      {recent.length ? (
        <>
          <GroupLabel>Recent</GroupLabel>
          {recent.map((app) => (
            <AppRow key={app.pkg} app={app} onOpened={opened} />
          ))}
          <GroupLabel>All apps</GroupLabel>
        </>
      ) : null}
      <div className={recent.length ? '' : 'pt-2'}>
        {shown.map((app) => (
          <AppRow key={app.pkg} app={app} onOpened={opened} />
        ))}
      </div>
    </Page>
  )
}

function AppRow({ app, onOpened }: { app: PhoneApp; onOpened: (pkg: string) => void }) {
  const toast = useToast()
  const fail = usePhoneFail('app.open')
  const [shortcuts, setShortcuts] = useState<AppShortcut[] | null>(null)
  const [open, setOpen] = useState(false)
  const launch = (shortcutId?: string) =>
    void request('app.open', { pkg: app.pkg, shortcutId })
      .then(() => {
        toast(`Opened ${app.label} on the phone`)
        onOpened(app.pkg)
      })
      .catch((e: unknown) => fail(e))
  const toggle = () => {
    setOpen((v) => !v)
    if (shortcuts) return
    request('app.shortcuts', { pkg: app.pkg })
      .then((r) => setShortcuts(r.shortcuts))
      .catch(() => setShortcuts([]))
  }
  return (
    <div className="group rounded-[16px] transition-colors hover:bg-ink/[0.04]">
      <div className="flex items-center gap-3 px-2">
        <button onClick={() => launch()} className="flex min-h-[52px] min-w-0 flex-1 items-center gap-3 text-left">
          <PhoneImage kind="icon" id={app.pkg} className="h-8 w-8 shrink-0 rounded-[9px]" />
          <span className="truncate text-[15.5px]">{app.label}</span>
        </button>
        <button onClick={toggle} title="Shortcuts" aria-label={`${app.label} shortcuts`} className={`grid h-9 w-9 place-items-center rounded-full text-ink/45 transition-opacity hover:bg-surface hover:text-ink focus-visible:opacity-100 group-hover:opacity-100 ${open ? '' : 'opacity-0'}`}>
          <motion.span animate={{ rotate: open ? 180 : 0 }} transition={softSpring} className="grid">
            <Icon icon={ArrowDown01Icon} size={18} />
          </motion.span>
        </button>
      </div>
      <AnimatePresence initial={false}>
        {open ? (
          <motion.div initial={{ height: 0, opacity: 0 }} animate={{ height: 'auto', opacity: 1 }} exit={{ height: 0, opacity: 0 }} transition={softSpring} className="overflow-hidden">
            <div className="flex flex-wrap gap-2 pb-3 pl-[52px] pr-2">
              {shortcuts === null ? (
                <span className="text-[13px] text-ink/40">Loading</span>
              ) : !shortcuts.length ? (
                <span className="text-[13px] text-ink/40">No shortcuts</span>
              ) : (
                shortcuts.map((s) => (
                  <button key={s.id} onClick={() => launch(s.id)} className="h-8 rounded-full bg-surface px-3 text-[13px] hover:bg-surface-strong liquid:glass liquid:hover:bg-surface-strong">
                    {s.label}
                  </button>
                ))
              )}
            </div>
          </motion.div>
        ) : null}
      </AnimatePresence>
    </div>
  )
}
