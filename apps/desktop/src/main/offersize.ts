/** Largest file a phone may offer: anything bigger is refused rather than written. */
export const MAX_OFFER_BYTES = 256 * 1024 ** 3

/** Whether an offer's declared size is one this computer will take. */
export const offerSizeOk = (size: unknown): size is number =>
  typeof size === 'number' && Number.isSafeInteger(size) && size >= 0 && size <= MAX_OFFER_BYTES
