import { describe, expect, test } from 'bun:test'
import type { PhoneItem } from '../src/shared/bridge'
import { itemFromUrl, itemUrl, previewOf } from '../src/shared/items'

describe('calmfile urls', () => {
  test('a phone file survives the trip, odd characters and all', () => {
    const item: PhoneItem = { kind: 'file', path: '/storage/emulated/0/Download/a #1 ? & ü %20.txt', name: 'a #1 ? & ü %20.txt', dir: false, size: 12, modified: 1700000000000 }
    expect(itemFromUrl(itemUrl(item))).toEqual(item)
  })

  test('a photo keeps its id and name', () => {
    const item: PhoneItem = { kind: 'photo', id: '42', name: 'IMG_1.jpg' }
    expect(itemFromUrl(itemUrl(item))).toEqual(item)
  })

  test('a video stays a video, so it streams in ranges', () => {
    const item: PhoneItem = { kind: 'video', id: 'video:77', name: 'VID_1.mp4' }
    expect(itemFromUrl(itemUrl(item))).toEqual(item)
  })

  test('other schemes and urls without a target are refused', () => {
    expect(itemFromUrl('file:///etc/passwd')).toBeNull()
    expect(itemFromUrl('calmfile://item/?name=x')).toBeNull()
    expect(itemFromUrl('not a url')).toBeNull()
  })
})

test('previews follow the extension first, then the mime type', () => {
  expect(previewOf('IMG.JPG')).toBe('image')
  expect(previewOf('clip.mp4')).toBe('video')
  expect(previewOf('scan', 'application/pdf')).toBe('pdf')
  expect(previewOf('notes', 'text/plain')).toBe('text')
  expect(previewOf('app.apk', 'application/vnd.android.package-archive')).toBe('none')
})
