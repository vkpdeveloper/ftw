import { describe, expect, test } from 'bun:test'
import { aboutVersion, restartPlace, updateStatus } from '../src/shared/updatestatus'

describe('update status in Settings > About', () => {
  test('says why when this copy does not update itself', () => {
    const status = updateStatus(undefined, null, 'This is a development copy of CalmOS, so it does not update itself.', null)
    expect(status.kind).toBe('off')
    expect(aboutVersion('0.1.57', status)).toEqual({ title: 'Version 0.1.57', sub: 'This is a development copy of CalmOS, so it does not update itself.', button: null })
  })

  test('says up to date only after a check reached the server', () => {
    expect(aboutVersion('0.1.57', updateStatus({ kind: 'idle' }, null, null, null)).title).toBe('Version 0.1.57')
    expect(aboutVersion('0.1.57', updateStatus({ kind: 'idle' }, null, null, 'ok'))).toEqual({ title: 'Version 0.1.57 · Up to date', button: { label: 'Check', enabled: true } })
    expect(aboutVersion('0.1.57', updateStatus({ kind: 'idle' }, null, null, 'failed')).title).toBe('Version 0.1.57 · Could not check')
  })

  test('a check or a download under way greys out Check', () => {
    expect(aboutVersion('0.1.57', updateStatus({ kind: 'checking' }, null, null, 'ok'))).toEqual({ title: 'Version 0.1.57 · Checking…', button: { label: 'Check', enabled: false } })
    const downloading = aboutVersion('0.1.57', updateStatus({ kind: 'downloading', version: '0.1.58' }, null, null, 'ok'))
    expect(downloading.title).toBe('Version 0.1.57 · Downloading 0.1.58…')
    expect(downloading.button?.enabled).toBe(false)
  })

  test('a ready version offers Restart to update, and a newer download takes over', () => {
    expect(aboutVersion('0.1.57', updateStatus({ kind: 'idle' }, '0.1.58', null, 'ok')).button).toEqual({ label: 'Restart to update', enabled: true })
    expect(aboutVersion('0.1.57', updateStatus({ kind: 'idle' }, '0.1.58', null, 'ok')).title).toBe('Version 0.1.57 · 0.1.58 is ready')
    expect(updateStatus({ kind: 'downloading', version: '0.1.59' }, '0.1.58', null, 'ok')).toEqual({ kind: 'downloading', version: '0.1.59' })
  })

  test('names the menu bar icon on a Mac and the tray icon elsewhere', () => {
    expect(restartPlace('darwin')).toBe('the CalmOS menu bar icon')
    expect(restartPlace('win32')).toBe('the CalmOS tray icon')
    expect(restartPlace('linux')).toBe('the CalmOS tray icon')
  })
})
