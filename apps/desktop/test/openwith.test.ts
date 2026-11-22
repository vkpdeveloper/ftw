import { describe, expect, test } from 'bun:test'
import { desktopEntryName, idsForMime, orderApps } from '../src/main/openwith'

describe('open with', () => {
  test('the default app leads, the rest go by name, copies of one app show once', () => {
    const apps = orderApps([
      { id: '/Applications/Zed.app', name: 'Zed', isDefault: false },
      { id: '/System/Cryptexes/Safari.app', name: 'Safari', isDefault: false },
      { id: '/System/Applications/Preview.app', name: 'Preview', isDefault: true },
      { id: '/Applications/Safari.app', name: 'Safari', isDefault: false },
    ])
    expect(apps.map((a) => a.name)).toEqual(['Preview', 'Safari', 'Zed'])
  })

  test('mime caches give the ids for that type only', () => {
    const cache = '[MIME Cache]\nimage/jpeg=org.gnome.eog.desktop;gimp.desktop;\nimage/jpeg2000=other.desktop;\n'
    expect(idsForMime(cache, 'image/jpeg')).toEqual(['org.gnome.eog.desktop', 'gimp.desktop'])
    expect(idsForMime(cache, 'image/png')).toEqual([])
  })

  test('a desktop entry gives its main name, and none when hidden', () => {
    const entry = '[Desktop Entry]\nName=Image Viewer\nName[de]=Bildbetrachter\n[Desktop Action new]\nName=New Window\n'
    expect(desktopEntryName(entry)).toBe('Image Viewer')
    expect(desktopEntryName('[Desktop Entry]\nName=Gone\nHidden=true\n')).toBeNull()
  })
})
