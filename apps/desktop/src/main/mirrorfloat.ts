/**
 * How the phone screen window sits among other windows, by system. Pure, so
 * it can be tested without Electron.
 *
 * macOS. Tiling window managers tile only a standard window at the normal
 * level that lives on one desktop (Space). yabai manages a window only when
 * it is not sticky (on more than one Space), its subrole is AXStandardWindow,
 * its level is the normal one and it can be moved
 * (window_manager_should_manage_window in src/window_manager.c, with
 * window_is_sticky, window_is_standard and window_level_is_standard in
 * src/window.c). Its own sticky windows carry the same window server tag
 * that "on every desktop" sets, so the window joins every desktop: tilers
 * leave it floating, at the normal level too, and Always on top stays a free
 * choice on top of that (the floating level). The other ways out were worse:
 * a panel never activates the app and always floats; a window that cannot be
 * resized floats in yabai only while it is at most 500 px on a side; a
 * borderless window changes how the system resizes and reads it. The zoom
 * button is greyed out (not fullscreenable), which AeroSpace takes as a
 * dialog and floats as well.
 *
 * Windows and Linux: as before. Linux tilers go by their own rules and the
 * window's type, not by workspaces, and Windows tiles nothing on its own.
 */
export interface MirrorFloat {
  /** On every desktop (Space), so tiling window managers leave it floating. */
  allDesktops: boolean
  /** The level Always on top keeps it at. */
  onTopLevel: 'floating'
}

export function mirrorFloat(platform: string): MirrorFloat {
  return { allDesktops: platform === 'darwin', onTopLevel: 'floating' }
}
