import { expect, test } from 'bun:test'
import { FEATURES } from '../src/shared/protocol'

test('the computer asks for adaptive bit rate along with the frequent live acks it depends on', () => {
  // The phone adapts only for a computer that lists both.
  expect(FEATURES).toContain('adaptiveBitrate')
  expect(FEATURES).toContain('liveAck')
})
