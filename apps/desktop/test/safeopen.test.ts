import { expect, test } from 'bun:test'
import { safeToOpen } from '../src/main/safeopen'

test('pictures, video, audio and documents open', () => {
  for (const name of ['IMG_1.JPG', 'clip.mp4', 'note.m4a', 'scan.pdf', 'list.txt', 'report.docx', 'sheet.xlsx', 'a.b.png']) {
    expect(safeToOpen(name)).toBe(true)
  }
})

test('programs, scripts, pages and anything unknown only show in their folder', () => {
  for (const name of [
    'setup.exe',
    'run.bat',
    'script.ps1',
    'page.html',
    'page.htm',
    'drawing.svg',
    'app.dmg',
    'x.app',
    'tool.jar',
    'link.lnk',
    'site.url',
    'go.command',
    'go.sh',
    'macro.docm',
    'old.doc',
    'pkg.apk',
    'archive.zip',
    'photo.jpg.exe',
    'trailing.pdf.',
    'noextension',
    '.pdf',
    '',
  ]) {
    expect(safeToOpen(name)).toBe(false)
  }
})
