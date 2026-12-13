import { describe, expect, test } from 'bun:test'
import { arithmetic, calculate, cleanRates, convertCurrency, convertTime, convertUnits, formatNumber, parseEcbRates, parseMoney, plainNumber, zoneOf, type Rates } from '../src/shared/barcalc'

// Noon UTC on a Sunday in December: London is on UTC, India 5:30 ahead, Tokyo 9.
const NOW = Date.UTC(2026, 11, 13, 12, 0)
const RATES: Rates = { date: '2026-12-11', fetched: NOW - 3600_000, rates: { USD: 1.05, INR: 89.5, GBP: 0.85, JPY: 160, CHF: 0.93 } }
const calc = (text: string, rates: Rates | null = RATES) => calculate(text, { rates, now: NOW, locale: 'en-US' })

describe('arithmetic', () => {
  test('sums, brackets and powers', () => {
    expect(arithmetic('2+2')).toBe(4)
    expect(arithmetic('(12+7)*3')).toBe(57)
    expect(arithmetic('2^10')).toBe(1024)
    expect(arithmetic('10 / 4')).toBe(2.5)
    expect(arithmetic('-3 * -2')).toBe(6)
    expect(arithmetic('7 mod 3')).toBe(1)
    expect(arithmetic('3 x 4')).toBe(12)
    expect(arithmetic('1,000 + 1')).toBe(1001)
  })

  test('functions and constants', () => {
    expect(arithmetic('sqrt(16)')).toBe(4)
    expect(arithmetic('round(2.6)')).toBe(3)
    expect(arithmetic('pi * 2')).toBeCloseTo(6.283185307, 8)
  })

  test('percent', () => {
    expect(arithmetic('18% of 2450')).toBe(441)
    expect(arithmetic('200 + 10%')).toBe(220)
    expect(arithmetic('200 - 25%')).toBe(150)
  })

  test('not a sum', () => {
    for (const text of ['5', 'hello', 'mod', '1/0', '2 +', '(1+2', 'instagram', '']) expect(arithmetic(text)).toBeNull()
  })

  test('the row shows the grouped number and copies the plain one', () => {
    expect(calc('2^10')).toMatchObject({ title: '1,024', copy: '1024' })
    expect(formatNumber(1234567.891, 'en-US')).toBe('1,234,567.891')
    expect(plainNumber(0.1 + 0.2)).toBe('0.3')
  })
})

describe('units', () => {
  test('length, weight, volume and time', () => {
    expect(convertUnits('5 km in mi', 'en-US')).toMatchObject({ title: '3.10686 mi', copy: '3.106855961' })
    expect(convertUnits('10 kg in lb', 'en-US')?.copy).toBe('22.04622622')
    expect(convertUnits('3 cups in ml', 'en-US')?.title).toBe('709.765 ml')
    expect(convertUnits('90 min in h', 'en-US')?.copy).toBe('1.5')
  })

  test('temperature', () => {
    expect(convertUnits('72 f in c', 'en-US')).toMatchObject({ title: '22.2222 °C' })
    expect(convertUnits('100 c to f', 'en-US')?.copy).toBe('212')
    expect(convertUnits('0 k in c', 'en-US')?.copy).toBe('-273.15')
  })

  test('data, decimal and binary', () => {
    expect(convertUnits('2.5 gb in mb', 'en-US')?.copy).toBe('2500')
    expect(convertUnits('1 gib in mib', 'en-US')?.copy).toBe('1024')
  })

  test('units of different kinds do not convert', () => {
    expect(convertUnits('5 km in kg', 'en-US')).toBeNull()
    expect(convertUnits('5 bananas in mi', 'en-US')).toBeNull()
  })
})

describe('time zones', () => {
  test('a time in one place, in another', () => {
    expect(convertTime('3pm ist in london', NOW, 'en-US')).toMatchObject({ copy: '9:30 AM', title: 'Sun 9:30 AM in London' })
    expect(convertTime('15:30 pst in ist', NOW, 'en-US')).toMatchObject({ copy: '5:00 AM', title: 'Mon 5:00 AM in Kolkata' })
  })

  test('the time now somewhere', () => {
    expect(convertTime('time in tokyo', NOW, 'en-US')).toMatchObject({ copy: '9:00 PM' })
  })

  test('zones by abbreviation, city and IANA name', () => {
    expect(zoneOf('ist')).toBe('Asia/Kolkata')
    expect(zoneOf('london')).toBe('Europe/London')
    expect(zoneOf('Asia/Tokyo')).toBe('Asia/Tokyo')
    expect(zoneOf('nowhere')).toBeNull()
  })
})

describe('currency', () => {
  test('converts through the euro with the rate date in the row', () => {
    expect(calc('100 usd in inr')).toMatchObject({ copy: '8523.81', detail: '$100.00 in INR, rate from Dec 11' })
    expect(calc('€50 to $')).toMatchObject({ copy: '52.5' })
  })

  test('words and symbols for currencies', () => {
    expect(parseMoney('20 euros in dollars')).toEqual({ amount: 20, from: 'EUR', to: 'USD' })
    expect(parseMoney('£5 to yen')).toEqual({ amount: 5, from: 'GBP', to: 'JPY' })
    expect(parseMoney('100 usd in inr x')).toBeNull()
  })

  test('says so when there are no rates yet', () => {
    expect(calc('100 usd in inr', null)).toMatchObject({ title: 'Currency rates are not here yet', missing: true })
  })

  test('a currency the rates do not have is no row', () => {
    expect(convertCurrency('100 usd in xyz', RATES, 'en-US')).toBeNull()
  })

  test("reads the European Central Bank's daily file", () => {
    const xml = `<?xml version="1.0" encoding="UTF-8"?>
<gesmes:Envelope xmlns:gesmes="http://www.gesmes.org/xml/2002-08-01" xmlns="http://www.ecb.int/vocabulary/2002-08-01/eurofxref">
  <gesmes:subject>Reference rates</gesmes:subject>
  <Cube>
    <Cube time='2026-12-11'>
      <Cube currency='USD' rate='1.0512'/>
      <Cube currency='JPY' rate='160.12'/>
      <Cube currency='GBP' rate='0.8461'/>
      <Cube currency='INR' rate='89.120'/>
      <Cube currency='CHF' rate='0.9312'/>
    </Cube>
  </Cube>
</gesmes:Envelope>`
    expect(parseEcbRates(xml, 5)).toEqual({ date: '2026-12-11', fetched: 5, rates: { USD: 1.0512, JPY: 160.12, GBP: 0.8461, INR: 89.12, CHF: 0.9312 } })
    expect(parseEcbRates('<html>Service unavailable</html>', 5)).toBeNull()
  })

  test('rates from disk are checked', () => {
    expect(cleanRates({ date: '2026-12-11', fetched: 1, rates: { USD: 1.05, bad: 2, GBP: -1 } })).toEqual({ date: '2026-12-11', fetched: 1, rates: { USD: 1.05 } })
    expect(cleanRates('nope')).toBeNull()
  })
})

describe('calculate', () => {
  test('a plain word or number is not an answer', () => {
    for (const text of ['hello', '5', 'whatsapp', 'deep 25', 'spent 20 on lunch']) expect(calc(text)).toBeNull()
  })
})
