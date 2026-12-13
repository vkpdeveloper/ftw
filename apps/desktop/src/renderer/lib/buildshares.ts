import { useMemo } from 'react'
import { parseUnsharedKey, unsharedKey, type Unshared } from '../../shared/buildshares'
import { useSnapshotPart } from './calm'

/** What the focused phone's build of CalmOS can't share at all; known while it is away too. */
export function useUnshared(): Unshared[] {
  const key = useSnapshotPart((s) => unsharedKey(s.phones.find((p) => p.id === s.phone?.id)?.unshared))
  return useMemo(() => parseUnsharedKey(key), [key])
}
