import { expect, test } from 'bun:test'
import { HISTORY_DEFAULT_DAYS, HISTORY_KEEP_DAYS, historyKeptNote } from '../src/shared/history'

test('a new history keeps 90 days, one of the choices', () => {
  expect(HISTORY_DEFAULT_DAYS).toBe(90)
  expect(HISTORY_KEEP_DAYS).toContain(HISTORY_DEFAULT_DAYS)
})

test('the first-visit note says how long, as Settings has it', () => {
  expect(historyKeptNote(90)).toBe('Kept on this computer for 90 days. Change in Settings.')
  expect(historyKeptNote(30)).toBe('Kept on this computer for 30 days. Change in Settings.')
  expect(historyKeptNote(365)).toBe('Kept on this computer for 1 year. Change in Settings.')
  expect(historyKeptNote(0)).toBe('Kept on this computer until you clear it. Change in Settings.')
})
