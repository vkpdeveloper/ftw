import { useEffect } from 'react'
import { useHasFeature, useRequest, useSnapshotPart } from '../lib/calm'
import { AwayNote, Empty, Skeleton } from '../ui/kit'
import { Browser } from './files/Browser'

export function Files() {
  const connected = useSnapshotPart((s) => !!s.phone?.connected)
  const phoneId = useSnapshotPart((s) => s.phone?.id ?? '')
  const has = useHasFeature('phonefiles')
  // Asked even while Phone files is off: a build without it answers unsupported, so the page doesn't point at a switch that isn't there.
  const [roots, reload] = useRequest('files.roots', connected ? {} : null)
  useEffect(() => {
    if (has) reload()
  }, [has, reload])
  if (!connected) return <Shell><AwayNote /></Shell>
  if (roots.state === 'error' && roots.code === 'unsupported') {
    return <Shell><Empty title="This phone does not share files" body="This version of CalmOS on the phone leaves phone files out. The full version shares them once you turn on Settings > Computers > Phone files." /></Shell>
  }
  if (!has) return <Shell><Empty title="Turn on Phone files on your phone" body="On your phone, open Settings > Computers > Phone files." /></Shell>
  if (roots.state === 'error') return <Shell><Empty title={roots.code === 'denied' ? 'Turn on Phone files on your phone' : 'Could not open phone files'} body={roots.message} /></Shell>
  if (roots.state === 'loading') return <Shell><Skeleton count={8} /></Shell>
  // Another phone is another page: nothing open, picked, searched or half dragged carries over.
  return <Browser key={phoneId} roots={roots.data.roots} />
}

function Shell({ children }: { children?: React.ReactNode }) {
  return (
    <div className="h-full px-6 pt-2">
      <h1 className="display pb-3 pt-1 text-[30px] leading-tight">Phone files</h1>
      {children}
    </div>
  )
}
