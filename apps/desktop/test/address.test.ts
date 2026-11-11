import { expect, test } from 'bun:test'
import { addressTarget, PHONE_PORT } from '../src/main/discovery'

test('a typed address pairs on the phone port unless it names one', () => {
  expect(addressTarget(' 192.168.1.20 ')).toEqual({ host: '192.168.1.20', port: PHONE_PORT })
  expect(addressTarget('pixel.tail1234.ts.net:4000')).toEqual({ host: 'pixel.tail1234.ts.net', port: 4000 })
  expect(addressTarget('[fd7a:115c:a1e0::1]')).toEqual({ host: 'fd7a:115c:a1e0::1', port: PHONE_PORT })
})

test('text that is not an address is refused', () => {
  for (const text of ['', 'my phone', '192.168.1', 'http://192.168.1.20', 'pixel:99999', '.local']) {
    expect(addressTarget(text)).toBeNull()
  }
})
