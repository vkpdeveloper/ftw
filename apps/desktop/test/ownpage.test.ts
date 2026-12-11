import { expect, test } from 'bun:test'
import { resolve } from 'node:path'
import { pathToFileURL } from 'node:url'
import { isOwnPage } from '../src/main/ownpage'

const file = '/Applications/CalmOS.app/Contents/Resources/app.asar/out/renderer/index.html'
/** The same kind of page as a path on the machine running the tests (a drive letter on Windows). */
const local = resolve('out/renderer/index.html')
const localUrl = pathToFileURL(local).href

test('the bundled page counts, with any query or hash', () => {
  expect(isOwnPage(localUrl, undefined, local)).toBe(true)
  expect(isOwnPage(`${localUrl}?w=bar#x`, undefined, local)).toBe(true)
})

test('other files, schemes and garbage do not', () => {
  expect(isOwnPage('file:///tmp/evil.html', undefined, file, 'darwin')).toBe(false)
  expect(isOwnPage(`file://${file.replace('index.html', 'other.html')}`, undefined, file, 'darwin')).toBe(false)
  expect(isOwnPage('https://example.com/index.html', undefined, file, 'darwin')).toBe(false)
  expect(isOwnPage('calmos-item://photo/1', undefined, file, 'darwin')).toBe(false)
  expect(isOwnPage('about:blank', undefined, file, 'darwin')).toBe(false)
  expect(isOwnPage('', undefined, file, 'darwin')).toBe(false)
})

test('a path with spaces matches its encoded URL', () => {
  const spaced = resolve('My Apps/out/renderer/index.html')
  expect(pathToFileURL(spaced).href).toContain('My%20Apps')
  expect(isOwnPage(pathToFileURL(spaced).href, undefined, spaced)).toBe(true)
})

test('while developing, only the dev server origin counts', () => {
  const dev = 'http://localhost:5173'
  expect(isOwnPage('http://localhost:5173/', dev, file, 'darwin')).toBe(true)
  expect(isOwnPage('http://localhost:5173/index.html?w=bar', dev, file, 'darwin')).toBe(true)
  expect(isOwnPage('http://localhost:5174/', dev, file, 'darwin')).toBe(false)
  expect(isOwnPage(`file://${file}`, dev, file, 'darwin')).toBe(false)
})
