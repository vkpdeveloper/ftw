// Which Durable Object region a room goes in: that of the Cloudflare data
// center the phone's connection comes in at. Values are Cloudflare's
// location hints.

import { COLOS } from './colos'

export const REGIONS = ['wnam', 'enam', 'sam', 'weur', 'eeur', 'apac-ne', 'apac-se', 'oc', 'afr', 'me'] as const
export type Region = (typeof REGIONS)[number]

/** The parts of `request.cf` this needs. */
export interface Where {
  colo?: string
  continent?: string
  country?: string
  longitude?: string | number
}

const MIDDLE_EAST = new Set(['AE', 'BH', 'IL', 'IQ', 'IR', 'JO', 'KW', 'LB', 'OM', 'PS', 'QA', 'SA', 'SY', 'YE'])
const NORTHEAST_ASIA = new Set(['CN', 'HK', 'JP', 'KP', 'KR', 'MN', 'MO', 'TW'])

const COLO_REGION = new Map<string, Region>()
for (const region of REGIONS) {
  for (const colo of COLOS[region].split(' ')) COLO_REGION.set(colo, region)
}

export function isRegion(value: unknown): value is Region {
  return typeof value === 'string' && (REGIONS as readonly string[]).includes(value)
}

/**
 * The data center's region, which is not always the device's: from some
 * networks Cloudflare takes a device's traffic far away (India to Paris on
 * the free plan), and the room belongs where the traffic is. A data center
 * missing from the table falls back to where the device is.
 */
export function regionOf(where: Where | undefined): Region {
  const byColo = where?.colo ? COLO_REGION.get(where.colo) : undefined
  if (byColo) return byColo
  const longitude = Number(where?.longitude)
  const country = where?.country ?? ''
  switch (where?.continent) {
    case 'NA':
      return longitude < -100 ? 'wnam' : 'enam'
    case 'SA':
      return 'sam'
    case 'EU':
      return longitude >= 15 ? 'eeur' : 'weur'
    case 'AS':
      if (MIDDLE_EAST.has(country)) return 'me'
      return NORTHEAST_ASIA.has(country) ? 'apac-ne' : 'apac-se'
    case 'OC':
    case 'AN':
      return 'oc'
    case 'AF':
      return 'afr'
    default:
      return 'enam'
  }
}
