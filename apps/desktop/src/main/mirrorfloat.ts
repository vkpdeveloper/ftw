/**
 * How the phone screen window sits among other windows, by system. Pure, so
 * it can be tested without Electron.
 *
 * macOS. yabai decides once whether to tile a window: when it first sees it
 * (the WINDOW_CREATED handler in src/event_loop.c, which calls
 * window_manager_create_and_add_window in src/window_manager.c). It does not
 * look again when the window's level or desktops change later, so a window
 * that was tiled then stays tiled. It leaves a window alone when it is sticky
 * (on more than one Space), when its subrole is not AXStandardWindow, when it
 * is not at the normal level, or when it cannot be moved
 * (window_manager_should_manage_window in src/window_manager.c, with
 * window_is_sticky, window_is_standard and window_level_is_standard in
 * src/window.c).
 *
 * On every desktop alone could land too late: yabai can see the window before
 * the window server has put it on every Space, and then tiles it. So the
 * window opens at the floating level, which yabai skips from the first look,
 * and settles back to the normal level after 1.5 s unless Always on top is on.
 * yabai keeps it floating after that. On every desktop stays too, so yabai
 * also floats it whenever it looks at all windows again, for example after
 * yabai restarts. Show on all desktops can turn that off: the window then
 * stays on the desktop it opened on, still floating, as yabai made up its
 * mind at the first look; only a yabai restart may tile it then. Always on
 * top stays a free choice on top of that (the
 * floating level). The other ways out were worse: a panel never activates the
 * app and always floats; a window that cannot be resized floats in yabai only
 * while it is at most 500 px on a side; a borderless window changes how the
 * system resizes and reads it. The zoom button is greyed out (not
 * fullscreenable), which AeroSpace takes as a dialog and floats as well.
 *
 * Windows and Linux: as before. Linux tilers go by their own rules and the
 * window's type, not by workspaces, and Windows tiles nothing on its own.
 */
export interface MirrorFloat {
  /** On every desktop (Space) unless Show on all desktops is off, so tiling window managers leave it floating. */
  allDesktops: boolean
  /** The level Always on top keeps it at. */
  onTopLevel: 'floating'
  /** Opens at the floating level whatever Always on top says, so tiling window managers float it from the start. */
  opensAbove: boolean
  /** How long after it is first shown a window that opened above settles to the level Always on top gives it. */
  settleMs: number
}

export function mirrorFloat(platform: string): MirrorFloat {
  const mac = platform === 'darwin'
  return { allDesktops: mac, onTopLevel: 'floating', opensAbove: mac, settleMs: mac ? 1500 : 0 }
}

/**
 * Once the window has settled: true to drop it to the normal level, false to
 * leave it where it is. Reads Always on top as it is then, not as it was when
 * the window opened, as it can be changed in the menu meanwhile.
 */
export function dropsAfterSettle(float: MirrorFloat, onTopNow: boolean): boolean {
  return float.opensAbove && !onTopNow
}

/** Whether the window is on every desktop now: where the system puts it there, and while Show on all desktops is on. */
export function onAllDesktops(float: MirrorFloat, chosen: boolean): boolean {
  return float.allDesktops && chosen
}
