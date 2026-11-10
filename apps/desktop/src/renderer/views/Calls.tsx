import { Call02Icon, CallEnd01Icon, Search01Icon } from '@hugeicons/core-free-icons'
import { useEffect, useState } from 'react'
import type { Contact } from '../../shared/protocol'
import { request, RequestError, useHasFeature, useSnapshot } from '../lib/calm'
import { Empty, Group, Icon, Page, PillField, RoundButton, Rise, Row, SolidButton, useToast } from '../ui/kit'

export function Calls() {
  const phone = useSnapshot().phone
  const has = useHasFeature('calls')
  const toast = useToast()
  const [query, setQuery] = useState('')
  const [contacts, setContacts] = useState<Contact[] | null>(null)
  const [denied, setDenied] = useState(false)

  useEffect(() => {
    const q = query.trim()
    if (!has || !q) {
      setContacts(null)
      return
    }
    let alive = true
    const timer = setTimeout(() => {
      request('contacts.search', { q })
        .then((r) => alive && setContacts(r.contacts))
        .catch((e: unknown) => {
          if (!alive) return
          setContacts([])
          setDenied(e instanceof RequestError && e.code === 'denied')
        })
    }, 220)
    return () => {
      alive = false
      clearTimeout(timer)
    }
  }, [query, has])

  const fail = (error: unknown) =>
    toast(error instanceof RequestError && error.code === 'denied' ? 'Allow calls for CalmOS on the phone first' : 'The phone could not do that')
  const dial = (number: string) => void request('call.dial', { number }).then(() => toast(`Calling ${number} on the phone`), fail)
  const looksLikeNumber = /^[+\d][\d\s()-]{2,}$/.test(query.trim())

  if (!phone?.connected) return <Page title="Calls"><Empty title="Your phone is away" /></Page>
  if (!has) return <Page title="Calls"><Empty title="Calls are off on the phone" body="Turn on calls in the phone's CalmOS settings for this computer." /></Page>

  const call = phone.call
  return (
    <Page title="Calls">
      {call ? (
        <Rise>
          <div className="mt-2 flex items-center gap-4 rounded-[20px] bg-ink/[0.07] px-5 py-4">
            <div className="min-w-0 flex-1">
              <div className="text-[12.5px] text-ink/45">{call.state === 'ringing' ? 'Incoming call' : 'On a call'}</div>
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
          onSubmit={() => (looksLikeNumber ? dial(query.trim()) : undefined)}
          placeholder="Search contacts or type a number"
          trailing={looksLikeNumber ? <RoundButton icon={Call02Icon} label="Call" size={38} active onClick={() => dial(query.trim())} /> : null}
        />
      </div>
      {contacts === null ? (
        <div className="px-2 pt-6 text-[13.5px] text-ink/45">The call rings on your phone. Answer it there, or use a headset paired with the phone.</div>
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
                  onClick={() => dial(number)}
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
