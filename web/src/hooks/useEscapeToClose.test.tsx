// @vitest-environment jsdom
import { afterEach, describe, expect, it, vi } from 'vitest'
import { cleanup, render } from '@solidjs/testing-library'
import { useEscapeToClose } from './useEscapeToClose'

/**
 * The Escape-to-close listener shared by MediaViewer and ShortcutsOverlay:
 * Escape on document preventDefaults and closes, other keys pass through
 * untouched, and the listener goes with the component.
 */

function mount(onClose: () => void) {
  return render(() => {
    useEscapeToClose(onClose)
    return <div data-testid="escape-box" />
  })
}

/** A keydown on document, returned so the test can read whether it was taken. */
function keyDown(key: string): KeyboardEvent {
  const event = new KeyboardEvent('keydown', { key, bubbles: true, cancelable: true })
  document.dispatchEvent(event)
  return event
}

afterEach(() => cleanup())

describe('useEscapeToClose', () => {
  it('Escape on document preventDefaults and closes, once per press', () => {
    const onClose = vi.fn()
    mount(onClose)

    const event = keyDown('Escape')
    expect(event.defaultPrevented).toBe(true)
    expect(onClose).toHaveBeenCalledTimes(1)

    keyDown('Escape')
    expect(onClose).toHaveBeenCalledTimes(2)
  })

  it('every other key passes through untouched', () => {
    const onClose = vi.fn()
    mount(onClose)

    for (const key of ['Enter', ' ', 'a', 'Tab']) {
      expect(keyDown(key).defaultPrevented, key).toBe(false)
    }
    expect(onClose).not.toHaveBeenCalled()
  })

  it('the listener goes with the component', () => {
    const onClose = vi.fn()
    const view = mount(onClose)
    keyDown('Escape')
    expect(onClose).toHaveBeenCalledTimes(1)

    view.unmount()
    const event = keyDown('Escape')
    expect(event.defaultPrevented).toBe(false)
    expect(onClose).toHaveBeenCalledTimes(1)
  })
})
