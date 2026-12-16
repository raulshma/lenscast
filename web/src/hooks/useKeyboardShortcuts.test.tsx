// @vitest-environment jsdom
import { afterEach, describe, expect, it, vi } from 'vitest'
import { cleanup, render } from '@solidjs/testing-library'
import { createSignal } from 'solid-js'
import { useKeyboardShortcuts, type ShortcutHandlers } from './useKeyboardShortcuts'
import { DEFAULT_KEYMAP, type Keymap } from '../lib/shortcuts'

// The one global keydown listener. Every rule (what a key may be, which
// action it fires) is lib/shortcuts', pinned in its own test; what is under
// test here is the listener's own contract with them: it reads the keymap at
// each keypress, so a rebind needs no reload, and it stands down on demand.
// The hook adds its listener on mount, so each test mounts an owner for it.

afterEach(() => cleanup())

type Options = Parameters<typeof useKeyboardShortcuts>[1]

function mountKeys(handlers: ShortcutHandlers, options: Options = {}) {
  const view = render(() => {
    useKeyboardShortcuts(handlers, options)
    return <div />
  })
  return view
}

/** A keydown on the page, as a browser reports it; `defaultPrevented` is the observable. */
function press(key: string, init: KeyboardEventInit = {}) {
  const event = new KeyboardEvent('keydown', { key, bubbles: true, cancelable: true, ...init })
  document.body.dispatchEvent(event)
  return event
}

const toggles = (): ShortcutHandlers => ({ 'toggle-web': vi.fn(), 'toggle-rtsp': vi.fn() })

describe('useKeyboardShortcuts', () => {
  it('with no map given, the defaults are in force', () => {
    const handlers = toggles()
    mountKeys(handlers)
    expect(press('w').defaultPrevented).toBe(true)
    expect(press('r').defaultPrevented).toBe(true)
    expect(handlers['toggle-web']).toHaveBeenCalledTimes(1)
    expect(handlers['toggle-rtsp']).toHaveBeenCalledTimes(1)
  })

  it('a key that is no shortcut is left to the page', () => {
    const handlers = toggles()
    mountKeys(handlers)
    expect(press('x').defaultPrevented).toBe(false)
    expect(press('F5').defaultPrevented).toBe(false)
    expect(handlers['toggle-web']).not.toHaveBeenCalled()
  })

  it('the map is read at each keypress: a rebind lands on the very next key', () => {
    const handlers = toggles()
    const [keymap, setKeymap] = createSignal<Keymap>({ ...DEFAULT_KEYMAP, 'toggle-web': 'k' })
    mountKeys(handlers, { keymap })
    press('w')
    expect(handlers['toggle-web']).not.toHaveBeenCalled()
    press('k')
    expect(handlers['toggle-web']).toHaveBeenCalledTimes(1)

    setKeymap({ ...DEFAULT_KEYMAP, 'toggle-web': 'j' })
    press('k')
    expect(handlers['toggle-web']).toHaveBeenCalledTimes(1)
    press('j')
    expect(handlers['toggle-web']).toHaveBeenCalledTimes(2)
  })

  it('an action with no key has no key', () => {
    const handlers = toggles()
    mountKeys(handlers, { keymap: () => ({ ...DEFAULT_KEYMAP, 'toggle-web': null }) })
    expect(press('w').defaultPrevented).toBe(false)
    expect(handlers['toggle-web']).not.toHaveBeenCalled()
  })

  it('a held key reports its repeats to the handler (the stepping ramp, issue #45)', () => {
    const gammaUp = vi.fn()
    mountKeys({ 'gamma-up': gammaUp })
    press('2')
    press('2', { repeat: true })
    press('2', { repeat: true })
    expect(gammaUp.mock.calls).toEqual([[false], [true], [true]])
  })

  it('shift is no part of a binding: "?" is shift plus "/"', () => {
    const help = vi.fn()
    mountKeys({ help })
    press('?', { shiftKey: true })
    expect(help).toHaveBeenCalledTimes(1)
  })

  it('suspended stands the listener down, and is read at event time', () => {
    const handlers = toggles()
    const [suspended, setSuspended] = createSignal(true)
    mountKeys(handlers, { suspended })
    expect(press('w').defaultPrevented).toBe(false)
    setSuspended(false)
    expect(press('w').defaultPrevented).toBe(true)
    expect(handlers['toggle-web']).toHaveBeenCalledTimes(1)
  })

  it('enabled is the older gate, read the same way', () => {
    const handlers = toggles()
    const [enabled, setEnabled] = createSignal(false)
    mountKeys(handlers, { enabled })
    press('w')
    expect(handlers['toggle-web']).not.toHaveBeenCalled()
    setEnabled(true)
    press('w')
    expect(handlers['toggle-web']).toHaveBeenCalledTimes(1)
  })

  it("a chord with Ctrl, Alt or Meta is the browser's", () => {
    const handlers = toggles()
    mountKeys(handlers)
    press('w', { ctrlKey: true })
    press('w', { metaKey: true })
    expect(handlers['toggle-web']).not.toHaveBeenCalled()
  })

  it('typing keeps its keys', () => {
    const handlers = toggles()
    mountKeys(handlers)
    const input = document.createElement('input')
    document.body.appendChild(input)
    const event = new KeyboardEvent('keydown', { key: 'w', bubbles: true, cancelable: true })
    input.dispatchEvent(event)
    expect(event.defaultPrevented).toBe(false)
    expect(handlers['toggle-web']).not.toHaveBeenCalled()
  })

  it('an action with no handler takes its key and does nothing else', () => {
    mountKeys({})
    expect(press('w').defaultPrevented).toBe(false)
  })

  it('the listener leaves with its owner', () => {
    const handlers = toggles()
    const view = mountKeys(handlers)
    view.unmount()
    expect(press('w').defaultPrevented).toBe(false)
    expect(handlers['toggle-web']).not.toHaveBeenCalled()
  })
})
