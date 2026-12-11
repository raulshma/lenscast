// @vitest-environment jsdom
import { afterEach, describe, expect, it, vi } from 'vitest'
import { cleanup, render } from '@solidjs/testing-library'
import { createSignal } from 'solid-js'
import { useModalTrap } from './useModalTrap'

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

function TrapFixture(props: {
  active: () => boolean
  onEscape: () => void
  escapeBlocked?: () => boolean
  trapBlocked?: () => boolean
  preventDefaultOnEscape?: boolean
  target?: 'document' | 'window'
}) {
  let container: HTMLDivElement | undefined
  useModalTrap(() => container, {
    active: () => props.active(),
    onEscape: () => props.onEscape(),
    escapeBlocked: props.escapeBlocked,
    trapBlocked: props.trapBlocked,
    preventDefaultOnEscape: props.preventDefaultOnEscape,
    target: props.target,
  })
  return (
    <div ref={container}>
      <button>first</button>
      <button>middle</button>
      <button>last</button>
    </div>
  )
}

function mountTrap(opts: { preventDefaultOnEscape?: boolean; target?: 'document' | 'window' } = {}) {
  const [open, setOpen] = createSignal(false)
  const onEscape = vi.fn()
  const gates = { escapeBlocked: false, trapBlocked: false }
  const rendered = render(() => (
    <>
      <button>outside</button>
      <TrapFixture
        active={open}
        onEscape={onEscape}
        escapeBlocked={() => gates.escapeBlocked}
        trapBlocked={() => gates.trapBlocked}
        preventDefaultOnEscape={opts.preventDefaultOnEscape}
        target={opts.target}
      />
    </>
  ))
  const outside = rendered.getByText('outside') as HTMLButtonElement
  const buttons = () => Array.from(rendered.container.querySelectorAll<HTMLButtonElement>('button'))
  const inside = () => buttons().filter((b) => b.textContent !== 'outside')
  return { gates, inside, onEscape, outside, rendered, setOpen }
}

async function openTrap(m: ReturnType<typeof mountTrap>) {
  m.outside.focus()
  m.setOpen(true)
  await flush()
}

describe('useModalTrap', () => {
  it('does nothing while inactive', async () => {
    const m = mountTrap()
    await flush()
    expect(document.body.style.overflow).toBe('')
    keydown(document, 'Escape')
    expect(m.onEscape).not.toHaveBeenCalled()
  })

  it('locks scroll and moves focus to the first focusable on activation', async () => {
    document.body.style.overflow = 'auto'
    const m = mountTrap()
    await openTrap(m)
    expect(document.body.style.overflow).toBe('hidden')
    expect(document.activeElement).toBe(m.inside()[0])
  })

  it('wraps Tab last-to-first and Shift+Tab first-to-last, leaving middle Tabs alone', async () => {
    const m = mountTrap()
    await openTrap(m)
    const [first, middle, last] = m.inside()

    middle.focus()
    const middleTab = keydown(middle, 'Tab')
    expect(middleTab.defaultPrevented).toBe(false)
    expect(document.activeElement).toBe(middle)

    last.focus()
    const tab = keydown(last, 'Tab')
    expect(tab.defaultPrevented).toBe(true)
    expect(document.activeElement).toBe(first)

    first.focus()
    const shiftTab = keydown(first, 'Tab', true)
    expect(shiftTab.defaultPrevented).toBe(true)
    expect(document.activeElement).toBe(last)
  })

  it('calls onEscape on Escape, honouring the escapeBlocked gate live', async () => {
    const m = mountTrap()
    await openTrap(m)
    const [first] = m.inside()

    const event = keydown(first, 'Escape')
    expect(m.onEscape).toHaveBeenCalledTimes(1)
    expect(event.defaultPrevented).toBe(false)

    m.gates.escapeBlocked = true
    keydown(first, 'Escape')
    expect(m.onEscape).toHaveBeenCalledTimes(1)

    m.gates.escapeBlocked = false
    keydown(first, 'Escape')
    expect(m.onEscape).toHaveBeenCalledTimes(2)
  })

  it('yields every key (Escape and Tab) while trapBlocked is true', async () => {
    const m = mountTrap()
    await openTrap(m)
    const [, , last] = m.inside()

    m.gates.trapBlocked = true
    keydown(document, 'Escape')
    expect(m.onEscape).not.toHaveBeenCalled()

    last.focus()
    const tab = keydown(last, 'Tab')
    expect(tab.defaultPrevented).toBe(false)
    expect(document.activeElement).toBe(last)

    m.gates.trapBlocked = false
    keydown(last, 'Tab')
    expect(document.activeElement).toBe(m.inside()[0])
  })

  it('preventDefaults Escape only when preventDefaultOnEscape is set', async () => {
    const m = mountTrap({ preventDefaultOnEscape: true })
    await openTrap(m)
    const event = keydown(m.inside()[0], 'Escape')
    expect(m.onEscape).toHaveBeenCalledTimes(1)
    expect(event.defaultPrevented).toBe(true)
  })

  it('listens on window only when target is window', async () => {
    const m = mountTrap({ target: 'window' })
    await openTrap(m)
    keydown(window, 'Escape')
    expect(m.onEscape).toHaveBeenCalledTimes(1)
  })

  it('listens on document (not window) when target is document', async () => {
    const m = mountTrap({ target: 'document' })
    await openTrap(m)

    keydown(window, 'Escape')
    expect(m.onEscape).not.toHaveBeenCalled()

    keydown(m.inside()[0], 'Escape')
    expect(m.onEscape).toHaveBeenCalledTimes(1)
  })

  it('restores the previous overflow and focus when deactivated', async () => {
    document.body.style.overflow = 'auto'
    const m = mountTrap()
    await openTrap(m)
    expect(document.activeElement).toBe(m.inside()[0])

    m.setOpen(false)
    await flush()
    expect(document.body.style.overflow).toBe('auto')
    expect(document.activeElement).toBe(m.outside)
  })

  it('restores overflow and focus on unmount', async () => {
    document.body.style.overflow = 'auto'
    const m = mountTrap()
    // The previously focused element must live outside the tree being
    // unmounted — inside it, the isConnected guard correctly skips refocus.
    const external = document.createElement('button')
    external.textContent = 'external'
    document.body.appendChild(external)
    try {
      external.focus()
      m.setOpen(true)
      await flush()
      expect(document.activeElement).toBe(m.inside()[0])

      m.rendered.unmount()
      await flush()
      expect(document.body.style.overflow).toBe('auto')
      expect(document.activeElement).toBe(external)
    } finally {
      external.remove()
    }
  })
})
