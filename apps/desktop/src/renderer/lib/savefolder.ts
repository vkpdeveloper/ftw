import { useSnapshotPart } from './calm'

/** Where saves from the phone land, as people read it: "Downloads/CalmOS", or a chosen folder's name. */
export const useSaveLabel = () => useSnapshotPart((s) => s.saveTo.label)
