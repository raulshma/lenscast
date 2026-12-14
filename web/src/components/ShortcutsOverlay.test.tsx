// @vitest-environment jsdom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { cleanup, render, screen, fireEvent } from '@solidjs/testing-library'
import ShortcutsOverlay from './ShortcutsOverlay'
import { DEFAULT_KEYMAP, SHORTCUT_ACTIONS, keyLabel } from '../lib/shortcuts'
import { SHORTCUTS_STORAGE_KEY, resetShortcutStoreForTests, shortcutStore } from '../lib/shortcutStore'
import { en } from '../i18n/en'
/** String-keyed view of the catalog for the dynamic-key lookups below. */
const enTable: Readonly<Record<string, string>> = en

// The shortcuts overlay lists every action with the key it fires right now,
// and is where that key is changed (issue #41). The rules behind a change —
// what a key may be, what happens to the action that held it — are pinned in
// lib/shortcuts.test.ts; this file pins the listening: the row that waits,
// the key that answers it before anything else hears it, and what is said.

const labelOf = (action: string) => enTable[`shortcuts.action.${action}`]
const row = (action: string) => document.querySelector(`[data-shortcut="${action}"]`) as HTMLElement
const keyButton = (action: string) => row(action).querySelector('.shortcuts-key-button') as HTMLButtonElement
const removeButton = (action: string) => row(action).querySelector('.shortcuts-remove') as HTMLButtonElement
const notice = () => document.querySelector('.shortcuts-notice') as HTMLElement
const resetButton = () => document.querySelector('.shortcuts-reset') as HTMLButtonElement
/** A keydown on the page, the way a real one travels: window (capture) → document. Returns the event. */
const press = (key: string, init: KeyboardEventInit = {}) => {
  const event = new KeyboardEvent('keydown', { key, bubbles: true, cancelable: true, ...init })
  fireEvent(document.body, event)
  return event
}

beforeEach(() => {
  resetShortcutStoreForTests()
  localStorage.removeItem(SHORTCUTS_STORAGE_KEY)
})

afterEach(() => cleanup())

describe('ShortcutsOverlay', () => {
  it('lists every action with its label and the key it fires now, plus the Escape row', () => {
    render(() => <ShortcutsOverlay onClose={() => { }} />)
    expect(screen.getByText('Keyboard shortcuts')).toBeTruthy()
    const rows = [...document.querySelectorAll('[data-shortcut]')]
    expect(rows.map((el) => el.getAttribute('data-shortcut'))).toEqual([...SHORTCUT_ACTIONS])
    for (const action of SHORTCUT_ACTIONS) {
      expect(screen.getByText(labelOf(action))).toBeTruthy()
      expect(keyButton(action).textContent, action).toBe(keyLabel(DEFAULT_KEYMAP[action]))
    }
    expect(screen.getByText(en['shortcuts.closeDialogs'])).toBeTruthy()
    expect(document.body.textContent).toContain('Esc')
  })

  it('Escape closes the overlay', () => {
    const onClose = vi.fn()
    render(() => <ShortcutsOverlay onClose={onClose} />)
    fireEvent.keyDown(document, { key: 'Escape' })
    expect(onClose).toHaveBeenCalledTimes(1)
  })

  it('the close button and a backdrop click close the overlay', () => {
    const onClose = vi.fn()
    const { container } = render(() => <ShortcutsOverlay onClose={onClose} />)
    fireEvent.click(screen.getByTitle('Close'))
    expect(onClose).toHaveBeenCalledTimes(1)
    // The backdrop is the overlay root itself (the modal stops propagation).
    fireEvent.click(container.firstElementChild!)
    expect(onClose).toHaveBeenCalledTimes(2)
    expect(vi.mocked(onClose).mock.calls.length).toBe(2)
  })
})

describe('changing a key', () => {
  const keyLabelOf = (action: string) => keyButton(action).textContent

  it('each key says what selecting it does', () => {
    render(() => <ShortcutsOverlay onClose={() => {}} />)
    expect(keyButton('capture').getAttribute('aria-label')).toBe('Change the key for "Capture photo"')
    expect(keyButton('capture').tagName).toBe('BUTTON')
  })

  it('selecting a key starts the wait there, and nothing else changes', () => {
    render(() => <ShortcutsOverlay onClose={() => {}} />)
    fireEvent.click(keyButton('capture'))
    expect(keyButton('capture').classList.contains('shortcuts-key-listening')).toBe(true)
    expect(keyLabelOf('capture')).toBe('Press a key…')
    expect(keyLabelOf('gallery')).toBe('G')
    expect(notice().textContent).toBe('')
  })

  it('the key that answers is bound, the wait ends, and storage holds the difference', () => {
    render(() => <ShortcutsOverlay onClose={() => {}} />)
    fireEvent.click(keyButton('capture'))
    press('x')
    expect(keyLabelOf('capture')).toBe('X')
    expect(keyButton('capture').classList.contains('shortcuts-key-listening')).toBe(false)
    expect(localStorage.getItem(SHORTCUTS_STORAGE_KEY)).toBe('{"capture":"x"}')
    expect(notice().textContent).toBe('')
  })

  it('the key that answers is heard by nothing else — not the shortcuts it still belongs to', () => {
    render(() => <ShortcutsOverlay onClose={() => {}} />)
    // The global shortcuts' listener: document, like hooks/useKeyboardShortcuts.
    const global = vi.fn()
    document.addEventListener('keydown', global)
    fireEvent.click(keyButton('snapshot'))
    const event = press('c', { ctrlKey: false })
    document.removeEventListener('keydown', global)
    // 'c' was Capture's key: it must not also take a photo.
    expect(global).not.toHaveBeenCalled()
    expect(event.defaultPrevented).toBe(true)
    expect(keyLabelOf('snapshot')).toBe('C')
    // The trade that comes with it: Capture holds Snapshot's key now.
    expect(keyLabelOf('capture')).toBe('S')
  })

  it('a key another action holds is a trade, and the notice says where that action went', () => {
    render(() => <ShortcutsOverlay onClose={() => {}} />)
    fireEvent.click(keyButton('capture'))
    press('g')
    expect(keyLabelOf('capture')).toBe('G')
    expect(keyLabelOf('gallery')).toBe('C')
    expect(notice().textContent).toBe('"Open / close gallery" now uses C.')
  })

  it('when the action had no key to give, the other one is left with none — and that is said too', () => {
    render(() => <ShortcutsOverlay onClose={() => {}} />)
    fireEvent.click(removeButton('capture'))
    expect(keyLabelOf('capture')).toBe('No key')

    fireEvent.click(keyButton('capture'))
    press('g')
    expect(keyLabelOf('capture')).toBe('G')
    expect(keyLabelOf('gallery')).toBe('No key')
    expect(notice().textContent).toBe('"Open / close gallery" has no key now.')
  })

  it('Escape cancels the wait instead of closing the overlay', () => {
    const onClose = vi.fn()
    render(() => <ShortcutsOverlay onClose={onClose} />)
    fireEvent.click(keyButton('stats'))
    press('Escape')
    expect(onClose).not.toHaveBeenCalled()
    expect(keyButton('stats').classList.contains('shortcuts-key-listening')).toBe(false)
    expect(keyLabelOf('stats')).toBe('T')
    expect(notice().textContent).toBe('Key change cancelled.')
    // With nothing waiting, Escape closes as ever.
    fireEvent.keyDown(document, { key: 'Escape' })
    expect(onClose).toHaveBeenCalledTimes(1)
  })

  it('a key that cannot be used is refused with a reason, and the wait stands', () => {
    render(() => <ShortcutsOverlay onClose={() => {}} />)
    fireEvent.click(keyButton('capture'))
    for (const key of ['Enter', ' ', 'F5']) {
      press(key)
      expect(keyButton('capture').classList.contains('shortcuts-key-listening'), key).toBe(true)
      expect(keyLabelOf('capture')).toBe('Press a key…')
    }
    expect(notice().textContent).toBe(en['shortcuts.invalidKey'])
    // Nothing was bound, so nothing was written.
    expect(localStorage.getItem(SHORTCUTS_STORAGE_KEY)).toBeNull()
  })

  it('a bare modifier is no answer yet; a chord with ctrl/alt/meta is refused', () => {
    render(() => <ShortcutsOverlay onClose={() => {}} />)
    fireEvent.click(keyButton('capture'))
    press('Shift')
    press('Control')
    expect(notice().textContent).toBe('')
    const chord = press('s', { ctrlKey: true })
    expect(chord.defaultPrevented).toBe(true) // the browser's Save never opens
    expect(notice().textContent).toBe(en['shortcuts.invalidKey'])
    expect(keyButton('capture').classList.contains('shortcuts-key-listening')).toBe(true)
    // Shift is part of the character, not a chord.
    press('K', { shiftKey: true })
    expect(keyLabelOf('capture')).toBe('K')
  })

  it('selecting another row while one waits moves the wait', () => {
    render(() => <ShortcutsOverlay onClose={() => {}} />)
    fireEvent.click(keyButton('capture'))
    fireEvent.click(keyButton('stats'))
    expect(keyButton('capture').classList.contains('shortcuts-key-listening')).toBe(false)
    expect(keyLabelOf('stats')).toBe('Press a key…')
    press('y')
    expect(keyLabelOf('stats')).toBe('Y')
    expect(keyLabelOf('capture')).toBe('C')
  })

  it('what storage already holds is what the rows show', () => {
    localStorage.setItem(SHORTCUTS_STORAGE_KEY, '{"toggle-rtmp":"k","snapshot":null}')
    resetShortcutStoreForTests()
    render(() => <ShortcutsOverlay onClose={() => {}} />)
    expect(keyLabelOf('toggle-rtmp')).toBe('K')
    expect(keyLabelOf('snapshot')).toBe('No key')
    expect(keyButton('snapshot').classList.contains('shortcuts-key-unbound')).toBe(true)
    expect(resetButton().disabled).toBe(false)
  })
})

describe('removing a key, and starting over', () => {
  it('the remove key leaves the action with no key, and stands down once it has none', () => {
    render(() => <ShortcutsOverlay onClose={() => {}} />)
    const remove = removeButton('snapshot')
    expect(remove.getAttribute('aria-label')).toBe('Remove the key for "Download snapshot"')
    expect(remove.disabled).toBe(false)
    fireEvent.click(remove)
    expect(keyButton('snapshot').textContent).toBe('No key')
    expect(removeButton('snapshot').disabled).toBe(true)
    expect(localStorage.getItem(SHORTCUTS_STORAGE_KEY)).toBe('{"snapshot":null}')
  })

  it('help has no key to take away', () => {
    render(() => <ShortcutsOverlay onClose={() => {}} />)
    expect(row('help').querySelector('.shortcuts-remove')).toBeNull()
  })

  it('the remove key is inert on the row that is waiting', () => {
    render(() => <ShortcutsOverlay onClose={() => {}} />)
    fireEvent.click(keyButton('gallery'))
    expect(removeButton('gallery').disabled).toBe(true)
  })

  it('reset is offered once anything differs, and brings the defaults back', () => {
    render(() => <ShortcutsOverlay onClose={() => {}} />)
    expect(resetButton().disabled).toBe(true)

    fireEvent.click(keyButton('capture'))
    press('x')
    expect(resetButton().disabled).toBe(false)

    fireEvent.click(resetButton())
    expect(keyButton('capture').textContent).toBe('C')
    expect(resetButton().disabled).toBe(true)
    expect(localStorage.getItem(SHORTCUTS_STORAGE_KEY)).toBe('{}')
    expect(notice().textContent).toBe('Back to the default keys.')
  })

  it('the notice is a status region, so each change is announced', () => {
    render(() => <ShortcutsOverlay onClose={() => {}} />)
    expect(notice().getAttribute('role')).toBe('status')
  })
})
