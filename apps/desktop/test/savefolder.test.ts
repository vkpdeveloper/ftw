import { describe, expect, test } from 'bun:test'
import { join } from 'node:path'
import { resolveSaveFolder } from '../src/main/savefolderPure'

const dirs = (...present: string[]) => (path: string) => present.includes(path)

describe('the save folder', () => {
  test('is a CalmOS folder in Downloads by default', () => {
    expect(resolveSaveFolder('', '/Users/me/Downloads', '/Users/me', dirs('/Users/me/Downloads'))).toEqual({
      dir: join('/Users/me/Downloads', 'CalmOS'),
      label: 'Downloads/CalmOS',
      chosen: false,
      missing: false,
    })
  })

  test('is the folder the person chose while it is there', () => {
    expect(resolveSaveFolder('/Volumes/Work/Phone', '/Users/me/Downloads', '/Users/me', dirs('/Volumes/Work/Phone', '/Users/me/Downloads'))).toEqual({
      dir: '/Volumes/Work/Phone',
      label: 'Phone',
      chosen: true,
      missing: false,
    })
  })

  test('falls back to the default while a chosen folder is gone, and says so', () => {
    const folder = resolveSaveFolder('/Volumes/Work/Phone', '/Users/me/Downloads', '/Users/me', dirs('/Users/me/Downloads'))
    expect(folder.dir).toBe(join('/Users/me/Downloads', 'CalmOS'))
    expect(folder.chosen).toBe(false)
    expect(folder.missing).toBe(true)
  })

  test('uses the home folder on a system with no Downloads', () => {
    expect(resolveSaveFolder('', undefined, '/home/me', dirs())).toEqual({ dir: join('/home/me', 'CalmOS'), label: 'CalmOS in your home folder', chosen: false, missing: false })
    expect(resolveSaveFolder('', '/home/me/Downloads', '/home/me', dirs()).label).toBe('CalmOS in your home folder')
  })

  test('a blank choice is no choice', () => {
    expect(resolveSaveFolder('   ', '/d', '/h', dirs('/d', '   ')).chosen).toBe(false)
  })

  test('a chosen drive root keeps a readable name', () => {
    expect(resolveSaveFolder('/', '/d', '/h', dirs('/', '/d')).label).toBe('/')
  })
})
