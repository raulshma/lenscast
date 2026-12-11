// @vitest-environment jsdom
import { afterEach, describe, expect, it, vi } from 'vitest'
import { cleanup, render } from '@solidjs/testing-library'
import { createSignal } from 'solid-js'
import ConfirmDialog from './ConfirmDialog'

afterEach(() => {
  cleanup()
  document.body.style.overflow = ''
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

function renderDialog() {
  const [open, setOpen] = createSignal(false)
  const [busy, setBusy] = createSignal(false)
  const onClose = vi.fn(() => setOpen(false))
  const rendered = render(() => (
    <>
      <button>outside</button>
      <ConfirmDialog
        open={open()}
        busy={busy()}
        title="Confirm title"
        message="Are you sure?"
        onClose={onClose}
        onConfirm={() => setOpen(false)}
      />
    </>
  ))
  const outside = rendered.getByText('outside') as HTMLButtonElement
  const focusables = () =>
    Array.from(rendered.container.querySelectorAll<HTMLElement>('.nx-confirm button:not([disabled])'))
  return { busy, setBusy, onClose, outside, setOpen, focusables, container: rendered.container }
}

describe('ConfirmDialog focus trap', () => {
  it('locks scroll, moves focus to the first action, wraps Tab both ways, and restores on close', async () => {
    document.body.style.overflow = 'auto'
    const { outside, setOpen, focusables } = renderDialog()

    outside.focus()
    setOpen(true)
    await flush()

    expect(document.body.style.overflow).toBe('hidden')
    const items = focusables()
    expect(items.length).toBe(2) // cancel + confirm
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

  it('closes on Escape without preventing the default', async () => {
    const { onClose, setOpen } = renderDialog()
    setOpen(true)
    await flush()

    const event = keydown(window, 'Escape')
    expect(onClose).toHaveBeenCalledTimes(1)
    expect(event.defaultPrevented).toBe(false)
  })

  it('blocks Escape and the scrim click while busy', async () => {
    const { container, onClose, setBusy, setOpen } = renderDialog()
    setOpen(true)
    await flush()
    setBusy(true)
    await flush()

    keydown(window, 'Escape')
    expect(onClose).not.toHaveBeenCalled()

    container.querySelector<HTMLElement>('.nx-modal-scrim')!.click()
    expect(onClose).not.toHaveBeenCalled()

    setBusy(false)
    await flush()
    keydown(window, 'Escape')
    expect(onClose).toHaveBeenCalledTimes(1)
  })

  it('closes on a scrim click when not busy', async () => {
    const { container, onClose, setOpen } = renderDialog()
    setOpen(true)
    await flush()

    container.querySelector<HTMLElement>('.nx-modal-scrim')!.click()
    expect(onClose).toHaveBeenCalledTimes(1)
  })
})
