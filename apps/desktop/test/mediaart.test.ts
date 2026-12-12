import { describe, expect, test } from 'bun:test'
import { MediaArt } from '../src/main/mediaart'

const jpeg = (fill: number) => Buffer.from([0xff, 0xd8, 0xff, fill, 1, 2, 3]).toString('base64')

describe('album art', () => {
  test('the snapshot gets a short URL that serves the same bytes', () => {
    const art = new MediaArt()
    const url = art.url(jpeg(1))!
    expect(url).toMatch(/^calmimg:\/\/art\/[0-9a-f]{24}$/)
    expect(art.url(jpeg(1))).toBe(url)
    expect(art.bytes(url)).toEqual(Buffer.from(jpeg(1), 'base64'))
  })

  test('a new track gets a new URL and the last few stay served', () => {
    const art = new MediaArt()
    const first = art.url(jpeg(1))!
    const second = art.url(jpeg(2))!
    expect(second).not.toBe(first)
    expect(art.bytes(first)).not.toBeNull()
    for (let i = 3; i < 20; i++) art.url(jpeg(i))
    expect(art.bytes(first)).toBeNull()
    expect(art.url(jpeg(1))).toBe(first)
  })

  test('no art and other image URLs are left alone', () => {
    const art = new MediaArt()
    expect(art.url(null)).toBeNull()
    expect(art.url(undefined)).toBeNull()
    expect(art.bytes('calmimg://photo/p1/42')).toBeNull()
    expect(art.bytes('calmimg://art/unknown')).toBeNull()
    expect(art.bytes('not a url')).toBeNull()
  })
})
