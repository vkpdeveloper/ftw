import { Call02Icon, CallEnd01Icon, Search01Icon } from '@hugeicons/core-free-icons'
import { useEffect, useState } from 'react'
import type { RecentCall } from '../../shared/bridge'
import { calm, request, RequestError, useContactSearch, useHasFeature, useRequest, useSnapshotPart } from '../lib/calm'
import { useUnshared } from '../lib/buildshares'
import { useRetry } from '../lib/retry'
import { callHistoryNote, callLine, callTitle, groupCalls, isMissed, type CallRow } from '../lib/callLog'
import { shortDate } from '../lib/format'
import { phoneErrorWords } from '../../shared/phoneerrors'
import { AwayNote, Empty, Group, Icon, Page, Pill, PillField, RoundButton, Rise, Row, Segmented, Skeleton, SolidButton, useToast } from '../ui/kit'

/** One empty list, so a phone without recent calls reads as the same value every time. */
const NO_RECENT: RecentCall[] = []

export function Calls() {
  const connected = useSnapshotPart((s) => !!s.phone?.connected)
  const call = useSnapshotPart((s) => s.phone?.call)
  const recentCalls = useSnapshotPart((s) => s.phone?.recentCalls ?? NO_RECENT)
  const has = useHasFeature('calls')
  const toast = useToast()
  const [query, setQuery] = useState('')
  const { contacts, denied } = useContactSearch(query, has)

  const fail = (error: unknown) =>
    toast(error instanceof RequestError && error.code === 'denied' ? 'Allow calls for CalmOS on the phone first' : 'The phone could not do that')
  const dial = async (number: string, name?: string) => {
    const outcome = await calm.invoke('dial', number, name)
    if (outcome.ok) toast(`Calling ${name || number} on the phone`)
    else fail(new RequestError(outcome.code, outcome.msg))
  }
  const looksLikeNumber = /^[+\d][\d\s()-]{2,}$/.test(query.trim())
  const hasLog = useHasFeature('calllog')
  // Asked even while Call history is off: a build without it answers unsupported, so the page doesn't point at a switch that isn't there.
  const [log, reloadLog] = useRequest('calllog.list', connected ? HISTORY : null)
  useEffect(() => {
    if (hasLog) reloadLog()
  }, [hasLog, reloadLog])
  // The Play build can't read the call log: the build probe knows it, and so does the phone's answer.
  const unshared = useUnshared()
  const logShared = !unshared.includes('calllog') && !(log.state === 'error' && log.code === 'unsupported')
  const historyNote = callHistoryNote({ hasLog, logShared })

  if (!connected) return <Page title="Calls"><AwayNote /></Page>
  if (!has && hasLog) return <Page title="Calls"><History /></Page>
  if (!has) {
    const turnOn = logShared ? 'Turn on Calls or Call history' : 'Turn on Calls'
    return <Page title="Calls"><Empty title="Calls are off on the phone" body={`On your phone, open Settings > Computers. ${turnOn}, then tap this computer and allow Calls and contacts.`} /></Page>
  }

  return (
    <Page title="Calls">
      {call ? (
        <Rise>
          <div className="mt-2 flex items-center gap-4 rounded-[20px] bg-ink/[0.07] px-5 py-4 liquid:bg-surface liquid:glass-rim">
            <div className="min-w-0 flex-1">
              <div className="text-[12.5px] text-muted">{call.state === 'ringing' ? 'Incoming call' : 'On a call'}</div>
              <div className="truncate text-[20px]">{call.name || call.number || 'Unknown number'}</div>
              {call.name && call.number ? <div className="truncate text-[13px] text-ink/50">{call.number}</div> : null}
            </div>
            {call.state === 'ringing' ? (
              <SolidButton onClick={() => void request('call.answer', {}).catch(fail)}>Answer</SolidButton>
            ) : null}
            <RoundButton icon={CallEnd01Icon} label={call.state === 'ringing' ? 'Decline' : 'Hang up'} size={44} onClick={() => void request('call.decline', {}).catch(fail)} />
          </div>
        </Rise>
      ) : null}
      <div className="pt-4">
        <PillField
          icon={Search01Icon}
          value={query}
          onChange={setQuery}
          onSubmit={() => (looksLikeNumber ? void dial(query.trim()) : undefined)}
          placeholder="Search contacts or type a number"
          find
          trailing={looksLikeNumber ? <RoundButton icon={Call02Icon} label="Call" size={38} active onClick={() => void dial(query.trim())} /> : null}
        />
      </div>
      {contacts === null && hasLog ? <History onDial={dial} /> : null}
      {contacts === null && !hasLog && recentCalls.length ? (
        <Group label="Recent">
          {recentCalls.map((recent, index) => (
            <Rise key={recent.number} index={index}>
              <Row
                title={recent.name || recent.number}
                sub={shortDate(recent.time)}
                onClick={() => void dial(recent.number, recent.name)}
                trailing={<span className="text-[13.5px] text-ink/50">Call</span>}
              />
            </Rise>
          ))}
        </Group>
      ) : null}
      {contacts === null ? (
        <div className="px-2 pt-6 text-[13.5px] text-muted">
          The call rings on your phone. Answer it there, or use a headset paired with the phone.
          {historyNote ? ` ${historyNote}` : null}
        </div>
      ) : denied ? (
        <Empty title="Contacts are not shared" body="Allow contacts for CalmOS on the phone to search them here." />
      ) : !contacts.length ? (
        <Empty title="No matches" />
      ) : (
        <Group>
          {contacts.flatMap((contact, ci) =>
            contact.numbers.map((number, ni) => (
              <Rise key={`${ci}-${number}`} index={ci + ni}>
                <Row
                  title={contact.name}
                  sub={number}
                  onClick={() => void dial(number, contact.name)}
                  trailing={<Icon icon={Call02Icon} size={18} className="text-ink/50" />}
                />
              </Rise>
            )),
          )}
        </Group>
      )}
    </Page>
  )
}

type Filter = 'all' | 'missed'
const FILTERS: { value: Filter; label: string }[] = [
  { value: 'all', label: 'All' },
  { value: 'missed', label: 'Missed' },
]

const HISTORY = { limit: 200 }

/**
 * The phone's call history (Settings > Computers > Call history on the phone). It asks again on its own when the phone says the log changed.
 * Without [onDial] (Calls is off) the rows only show, since calling needs Calls.
 */
function History({ onDial }: { onDial?: (number: string, name?: string) => Promise<void> }) {
  const [calls, reload] = useRequest('calllog.list', HISTORY)
  const again = useRetry(calls, reload)
  const phone = useSnapshotPart((s) => s.phone?.name || 'The phone')
  const [filter, setFilter] = useState<Filter>('all')
  if (calls.state === 'loading') return <div className="pt-4"><Skeleton count={6} /></div>
  if (calls.state === 'error') {
    const body = calls.code === 'denied' ? 'Turn on Call history in Settings > Computers on the phone.' : phoneErrorWords(calls.code, calls.message, 'calllog.list', phone).text
    return <Empty title="Could not load call history" body={body} action={<Pill onClick={again.retry} disabled={again.waiting}>{again.waiting ? 'Trying again…' : 'Try again'}</Pill>} />
  }
  const list = filter === 'missed' ? calls.data.calls.filter(isMissed) : calls.data.calls
  const days = groupCalls(list)
  return (
    <>
      <div className="w-[220px] px-1 pt-4">
        <Segmented options={FILTERS} value={filter} onChange={setFilter} />
      </div>
      {!days.length ? <Empty title={filter === 'missed' ? 'No missed calls' : 'No calls yet'} /> : null}
      {days.map((day) => (
        <Group key={day.day} label={day.day}>
          {day.rows.map((row, index) => (
            <Rise key={row.key} index={index}>
              <HistoryRow row={row} onDial={onDial} />
            </Rise>
          ))}
        </Group>
      ))}
    </>
  )
}

function HistoryRow({ row, onDial }: { row: CallRow; onDial?: (number: string, name?: string) => Promise<void> }) {
  const missed = isMissed(row)
  const title = `${callTitle(row)}${row.count > 1 ? ` (${row.count})` : ''}`
  const sub = `${callLine(row)} · ${new Date(row.time).toLocaleTimeString([], { hour: 'numeric', minute: '2-digit' })}`
  if (row.hidden || !onDial) return <Row title={title} sub={sub} />
  return (
    <div className="flex min-h-[54px] w-full items-center gap-1 pr-3">
      <button
        onClick={() => void onDial(row.number, row.name)}
        title={`Call ${callTitle(row)}`}
        className="min-w-0 flex-1 px-[18px] py-2.5 text-left transition-colors hover:bg-ink/[0.04] active:bg-ink/[0.07]"
      >
        <div className={`truncate text-[15px] ${row.fresh ? 'font-semibold' : ''}`}>{title}</div>
        <div className={`mt-0.5 truncate text-[12.5px] ${missed ? 'text-ink/70' : 'text-muted'}`}>{sub}</div>
      </button>
      <button
        onClick={() => void calm.invoke('textBack', row.number, row.name)}
        className="shrink-0 rounded-full px-2.5 py-1 text-[13px] text-ink/50 hover:text-ink"
      >
        Text
      </button>
      <Icon icon={Call02Icon} size={18} className="shrink-0 text-ink/50" />
    </div>
  )
}
