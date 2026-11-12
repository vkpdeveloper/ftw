// Right-click menus: shadcn/ui's Context Menu on Radix, in our own look. A
// lifted dark (or light) surface, soft corners, rows like the kit's, and a
// quick spring in from where it opened.
import { ArrowRight01Icon } from '@hugeicons/core-free-icons'
import * as Menu from '@radix-ui/react-context-menu'
import { motion } from 'motion/react'
import type { ComponentProps, ReactNode } from 'react'
import { Icon, spring } from './kit'

export const ContextMenu = Menu.Root
export const ContextMenuTrigger = Menu.Trigger
export const ContextMenuSub = Menu.Sub

// Opaque, a step off the page colour, so it reads as floating over anything.
// In Liquid glass it is a glass panel, and the row under the pointer a brighter capsule with a rim.
const surface =
  'z-50 min-w-[210px] max-w-[300px] overflow-y-auto rounded-[16px] p-1.5 text-[13.5px] text-ink outline-none ' +
  'max-h-[var(--radix-context-menu-content-available-height)] [background:color-mix(in_srgb,var(--ink)_9%,var(--bg))] ' +
  'shadow-[0_0_0_1px_color-mix(in_srgb,var(--ink)_8%,transparent),0_14px_40px_rgb(0_0_0/0.4)] liquid:glass-panel'

const row =
  'flex h-9 w-full cursor-default select-none items-center gap-2.5 rounded-[10px] px-3 outline-none ' +
  'data-[highlighted]:bg-ink/[0.09] data-[disabled]:opacity-40 data-[state=open]:bg-ink/[0.09] ' +
  'liquid:data-[highlighted]:bg-surface-strong liquid:data-[highlighted]:glass-rim liquid:data-[state=open]:bg-surface-strong liquid:data-[state=open]:glass-rim'

const rise = {
  initial: { opacity: 0, scale: 0.96 },
  animate: { opacity: 1, scale: 1 },
  transition: spring,
  style: { transformOrigin: 'var(--radix-context-menu-content-transform-origin)' },
}

export function ContextMenuContent({ children, ...props }: ComponentProps<typeof Menu.Content>) {
  return (
    <Menu.Portal>
      <Menu.Content collisionPadding={8} {...props} asChild>
        <motion.div className={surface} {...rise}>
          {children}
        </motion.div>
      </Menu.Content>
    </Menu.Portal>
  )
}

export function ContextMenuItem({ children, leading, ...props }: ComponentProps<typeof Menu.Item> & { leading?: ReactNode }) {
  return (
    <Menu.Item className={row} {...props}>
      {leading}
      <span className="min-w-0 flex-1 truncate">{children}</span>
    </Menu.Item>
  )
}

export function ContextMenuSeparator() {
  return <Menu.Separator className="mx-2 my-1 h-px bg-ink/[0.08]" />
}

export function ContextMenuSubTrigger({ children, ...props }: ComponentProps<typeof Menu.SubTrigger>) {
  return (
    <Menu.SubTrigger className={row} {...props}>
      <span className="min-w-0 flex-1 truncate">{children}</span>
      <Icon icon={ArrowRight01Icon} size={14} className="-mr-1 shrink-0 text-ink/45" />
    </Menu.SubTrigger>
  )
}

export function ContextMenuSubContent({ children, ...props }: ComponentProps<typeof Menu.SubContent>) {
  return (
    <Menu.Portal>
      <Menu.SubContent collisionPadding={8} sideOffset={4} alignOffset={-6} {...props} asChild>
        <motion.div className={surface} {...rise}>
          {children}
        </motion.div>
      </Menu.SubContent>
    </Menu.Portal>
  )
}
