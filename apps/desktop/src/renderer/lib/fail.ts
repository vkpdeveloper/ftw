import { phoneErrorWords, type ErrorWords } from '../../shared/phoneerrors'
import { useToast } from '../ui/kit'
import { RequestError, useSnapshotPart } from './calm'

/** Plain words for a failed request [t] to [phone]; the phone's own words go in detail. */
export function failWords(error: unknown, t: string | null, phone: string): ErrorWords {
  if (error instanceof RequestError) return phoneErrorWords(error.code, error.message, t, phone)
  return { text: 'The phone did not respond', detail: null }
}

/** Shows a failed request in a toast, in plain words, with the phone's own words under Details. */
export function usePhoneFail(t: string | null = null) {
  const toast = useToast()
  const phone = useSnapshotPart((s) => s.phone?.name || 'The phone')
  return (error: unknown, request: string | null = t) => {
    const words = failWords(error, request, phone)
    toast(words.text, undefined, words.detail ?? undefined)
  }
}
