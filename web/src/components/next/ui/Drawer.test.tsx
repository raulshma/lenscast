// @vitest-environment jsdom
import { afterEach, describe, expect, it, vi } from 'vitest'
import { cleanup, render } from '@solidjs/testing-library'
import { createSignal } from 'solid-js'
import Drawer from './Drawer'
import ConfirmDialog from './ConfirmDialog'

afterEach(() => {
  cleanup()
  document.body.style.overflow = ''
  // A hand-appended .nx-modal-scrim (the defer test below) is outside the
  // testing-library tree; the rendered ConfirmDialog scrim dies with cleanup.
  document.querySelectorAll(':scope > body > .nx-modal-scrim').forEach((el) => el.remove())
})

const flush = async () => {
  await Promise.resolve()
  await Promise.resolve()
  await new Promise((resolve) => setTimeout(resolve, 0))
}

const keydown = (target: EventTarget, key: string, shiftKey = false) => {
  const event = new KeyboardEvent('keydown', { key, shiftKey, bubbles: true, cancelable: true })
  target.dispatchEvent(event)
  return event
}

function renderDrawer() {
  const [open, setOpen] = createSignal(false)
  const onClose = vi.fn(() => setOpen(false))
  const rendered = render(() => (
    <>
      <button>outside</button>
      <Drawer open={open()} onClose={onClose} title="Drawer title">
        <button>inside first</button>
        <button>inside last</button>
      </Drawer>
    </>
  ))
  const outside = rendered.getByText('outside') as HTMLButtonElement
  const focusables = () =>
    Array.from(rendered.container.querySelectorAll<HTMLElement>('.nx-drawer button:not([disabled])'))
  return { onClose, outside, setOpen, focusables }
}

describe('Drawer focus trap', () => {
  it('locks scroll, moves focus into the panel, wraps Tab both ways, and restores on close', async () => {
    document.body.style.overflow = 'auto'
    const { outside, setOpen, focusables } = renderDrawer()

    outside.focus()
    setOpen(true)
    await flush()

    expect(document.body.style.overflow).toBe('hidden')
    const items = focusables()
    expect(items.length).toBe(3) // header close button + the two children
    expect(document.activeElement).toBe(items[0])

    const last = items[items.length - 1]
    last.focus()
    const tab = keydown(last, 'Tab')
    expect(tab.defaultPrevented).toBe(true)
    expect(document.activeElement).toBe(items[0])

    items[0].focus()
    const shiftTab = keydown(items[0], 'Tab', true)
    expect(shiftTab.defaultPrevented).toBe(true)
    expect(document.activeElement).toBe(last)

    setOpen(false)
    await flush()
    expect(document.body.style.overflow).toBe('auto')
    expect(document.activeElement).toBe(outside)
  })

  it('closes on Escape and prevents the default', async () => {
    const { onClose, setOpen } = renderDrawer()
    setOpen(true)
    await flush()

    const event = keydown(document, 'Escape')
    expect(onClose).toHaveBeenCalledTimes(1)
    expect(event.defaultPrevented).toBe(true)
  })

  it('defers every key (Escape and Tab alike) while a modal scrim is present', async () => {
    const { onClose, setOpen, focusables } = renderDrawer()
    setOpen(true)
    await flush()

    const scrim = document.createElement('div')
    scrim.className = 'nx-modal-scrim'
    document.body.appendChild(scrim)
    try {
      const escape = keydown(document, 'Escape')
      expect(onClose).not.toHaveBeenCalled()
      expect(escape.defaultPrevented).toBe(false)

      const items = focusables()
      const last = items[items.length - 1]
      last.focus()
      const tab = keydown(last, 'Tab')
      expect(tab.defaultPrevented).toBe(false)
      expect(document.activeElement).toBe(last)
    } finally {
      scrim.remove()
    }

    keydown(document, 'Escape')
    expect(onClose).toHaveBeenCalledTimes(1)
  })

  it('yields Escape to a ConfirmDialog mounted beside it (the InspectorConfigurator shape)', async () => {
    const [drawerOpen, setDrawerOpen] = createSignal(false)
    const [confirmOpen, setConfirmOpen] = createSignal(false)
    const drawerOnClose = vi.fn(() => setDrawerOpen(false))
    const confirmOnClose = vi.fn(() => setConfirmOpen(false))
    const { container, getByText } = render(() => (
      <>
        <button>outside</button>
        <Drawer open={drawerOpen()} onClose={drawerOnClose} title="Drawer">
          <button>inside</button>
        </Drawer>
        <ConfirmDialog
          open={confirmOpen()}
          title="Confirm"
          message="Are you sure?"
          onClose={confirmOnClose}
          onConfirm={() => setConfirmOpen(false)}
        />
      </>
    ))
    const outside = getByText('outside') as HTMLButtonElement
    expect(container.querySelector('.nx-drawer')).toBeNull()

    outside.focus()
    setDrawerOpen(true)
    setConfirmOpen(true)
    await flush()

    // First Escape belongs to the dialog on top; the drawer stays open and
    // the scroll lock the dialog stacked on top of the drawer's survives.
    keydown(document.activeElement!, 'Escape')
    await flush()
    expect(confirmOnClose).toHaveBeenCalledTimes(1)
    expect(drawerOnClose).not.toHaveBeenCalled()
    expect(container.querySelector('.nx-drawer')).not.toBeNull()
    expect(document.body.style.overflow).toBe('hidden')

    // With the dialog gone, the next Escape reaches the drawer.
    keydown(document.activeElement!, 'Escape')
    await flush()
    expect(drawerOnClose).toHaveBeenCalledTimes(1)
    expect(document.body.style.overflow).toBe('')
  })
})
