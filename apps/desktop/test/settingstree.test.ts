import { describe, expect, test } from 'bun:test'
import { foldWords, matchSections, sectionLabel, SETTINGS_TREE } from '../src/shared/settingstree'

describe('the settings tree', () => {
  test('has the fourteen sections in order, each once', () => {
    expect(SETTINGS_TREE.map((s) => s.label)).toEqual([
      'Phones',
      'Notifications',
      'Notification history',
      'Phone screen',
      'Keyboard shortcuts',
      'Deep mode on this computer',
      'Phone as a remote',
      'Phone as a mic',
      'Phone as a headset',
      'AI agents',
      'This computer',
      'Calls',
      'Privacy and storage',
      'About',
    ])
    expect(new Set(SETTINGS_TREE.map((s) => s.id)).size).toBe(SETTINGS_TREE.length)
  })

  test('an empty search shows every section but the hidden ones', () => {
    expect(matchSections('')).toHaveLength(14)
    expect(matchSections('   ', new Set(['calls']))).not.toContain('calls')
    expect(matchSections('', new Set(['calls']))).toHaveLength(13)
    expect(matchSections('microphone')).toEqual(['mic'])
    expect(matchSections('earbuds')).toEqual(['headset'])
  })

  test('a search finds sections by their name or the rows in them', () => {
    expect(matchSections('banners')).toEqual(['notifications'])
    expect(matchSections('keep for')).toEqual(['history'])
    expect(matchSections('UPDATES')).toEqual(['about'])
    expect(matchSections('folder')).toEqual(['computer'])
    expect(matchSections('screenshots')).toEqual(['computer'])
    expect(matchSections('always on top')).toEqual(['phoneScreen'])
    expect(matchSections('main display')).toEqual(['notifications'])
    expect(matchSections('from the bar')).toEqual(['shortcuts', 'privacy'])
    expect(matchSections('contacts')).toEqual(['privacy'])
    expect(matchSections('search or ask')).toEqual(['shortcuts', 'privacy'])
    expect(matchSections('mcp')).toEqual(['agents'])
    expect(matchSections('codex')).toEqual(['agents'])
  })

  test('every word typed has to be there, in any order', () => {
    expect(matchSections('top always')).toEqual(['phoneScreen'])
    expect(matchSections('banners folder')).toEqual([])
  })

  test('hyphens, apostrophes and accents are forgiven', () => {
    expect(matchSections('wifi')).toEqual(['phones'])
    expect(matchSections('whats new')).toEqual(['about'])
    expect(matchSections('What’s new')).toEqual(['about'])
    expect(foldWords('Écran Wi‑Fi')).toBe('ecran wifi')
  })

  test('a hidden section is never found', () => {
    expect(matchSections('hands-free')).toEqual(['calls'])
    expect(matchSections('hands-free', new Set(['calls']))).toEqual([])
  })

  test('names come from the tree', () => {
    expect(sectionLabel('privacy')).toBe('Privacy and storage')
  })
})
