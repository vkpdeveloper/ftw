import { describe, expect, test } from 'bun:test'
import { hiddenViews } from '../src/shared/buildshares'
import { DOCK_LABELS_MIN_WIDTH, dockItems, dockLabels, dockTip, SETTINGS_ITEM } from '../src/shared/dock'

const keys = (accelerator: string) => accelerator.replace('CmdOrCtrl+', '⌘')

describe('the dock', () => {
  test('the nine pages in View menu order with their keys; Assistant and Settings are not in the pill', () => {
    expect(dockItems([], true).map((item) => `${item.label} ${keys(item.accelerator)}`)).toEqual([
      'Home ⌘1',
      'Notifications ⌘2',
      'Messages ⌘3',
      'Calls ⌘4',
      'Photos ⌘5',
      'Phone files ⌘6',
      'Apps ⌘7',
      'Lists ⌘8',
      'Screen time ⌘9',
    ])
  })

  test('a Play build phone leaves Messages and Phone files out; the rest keep their keys', () => {
    const items = dockItems(hiddenViews(['texts', 'phonefiles']), true)
    expect(items.map((item) => item.view)).toEqual(['home', 'notifications', 'calls', 'photos', 'apps', 'lists', 'time'])
    expect(items.find((item) => item.view === 'calls')?.accelerator).toBe('CmdOrCtrl+4')
  })

  test('with no phone paired only Home and Screen time work', () => {
    const on = dockItems([], false).filter((item) => !item.off).map((item) => item.view)
    expect(on).toEqual(['home', 'time'])
  })

  test('labels show under the icons from 1100 px wide', () => {
    expect(DOCK_LABELS_MIN_WIDTH).toBe(1100)
    expect(dockLabels(720)).toBe(false)
    expect(dockLabels(1099)).toBe(false)
    expect(dockLabels(1100)).toBe(true)
    expect(dockLabels(1440)).toBe(true)
  })

  test('tooltips name the page with its key, or say why it is dimmed', () => {
    const [, notifications] = dockItems([], false)
    const messages = dockItems([], true)[2]
    expect(dockTip(messages, keys)).toBe('Messages ⌘3')
    expect(dockTip(notifications, keys)).toBe('Notifications: pair a phone to use')
    expect(dockTip(SETTINGS_ITEM, (a) => a.replace('CmdOrCtrl+', '⌘'))).toBe('Settings ⌘,')
  })
})
