import { expect, test } from 'bun:test'
import { isOpenablePart, isPartId, partFileName } from '../src/main/textparts'

test('pictures, sound and video from a text open; programs and scripts do not', () => {
  for (const name of ['IMG_1.JPG', 'clip.mp4', 'voice.amr', 'card.vcf', 'notes.txt']) expect(isOpenablePart(name)).toBe(true)
  for (const name of ['setup.exe', 'run.bat', 'a.hta', 'a.lnk', 'a.jpg.exe', 'a.command', 'a.desktop', 'a.svg', 'a.html', 'a.exe.', 'noext'])
    expect(isOpenablePart(name)).toBe(false)
})

test('part ids are the phone row number only', () => {
  expect(isPartId('42')).toBe(true)
  expect(isPartId('..')).toBe(false)
  expect(isPartId('1/2')).toBe(false)
  expect(isPartId('')).toBe(false)
  expect(isPartId(42)).toBe(false)
})

test('an attachment name stays in its folder', () => {
  expect(partFileName('../../evil.jpg', '7')).toBe('evil.jpg')
  expect(partFileName('..\\x\\a:b.png', '7')).toBe('a_b.png')
  expect(partFileName('..', '7')).toBe('7')
  expect(partFileName(undefined, '7')).toBe('7')
})
