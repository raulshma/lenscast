// @vitest-environment jsdom
import { describe, expect, it } from 'vitest'
import { createMemo, createRoot } from 'solid-js'
import type { ShortcutStore } from './shortcutStore'
import { SHORTCUTS_STORAGE_KEY, createShortcutStore, resetShortcutStoreForTests, shortcutStore } from './shortcutStore'

// The remappable keymap's persisted state (issue #41): what storage holds is
// the differences from the defaults, every change is written through, and a
// storage that refuses writes never costs the operator the key they just set.

interface Fixture {
  store: ShortcutStore
  /** Everything the store wrote, in order. */
  writes: string[]
}

/** A store over a fake storage, inside its own root so its memos are disposed with the test. */
function withStore(stored: string | null, run: (fixture: Fixture) => void) {
  createRoot((dispose) => {
    const writes: string[] = []
    run({
      writes,
      store: createShortcutStore({
        get: () => stored,
        set: (value) => {
          writes.push(value)
        },
      }),
    })
    dispose()
  })
}

describe('createShortcutStore', () => {
  it('starts on the defaults and is not custom', () => {
    withStore(null, ({ store }) => {
      expect(store.keymap().capture).toBe('c')
      expect(store.keymap()['toggle-rtmp']).toBe('m')
      expect(store.isCustom()).toBe(false)
      expect(store.listening()).toBeNull()
    })
  })

  it('reads what storage holds', () => {
    withStore('{"capture":"g","gallery":"c","stats":null}', ({ store }) => {
      expect(store.keymap().capture).toBe('g')
      expect(store.keymap().gallery).toBe('c')
      expect(store.keymap().stats).toBeNull()
      expect(store.isCustom()).toBe(true)
    })
  })

  it('corrupt storage is the defaults, not a broken app', () => {
    withStore('{oops', ({ store }) => {
      expect(store.isCustom()).toBe(false)
      expect(store.keymap().help).toBe('?')
    })
  })

  it('commit binds the key to the listening action, ends the wait, and stores the difference alone', () => {
    withStore(null, ({ store, writes }) => {
      store.startListening('capture')
      expect(store.listening()).toBe('capture')
      expect(store.commit('x')).toEqual({ overrides: { capture: 'x' }, displaced: null })
      expect(store.keymap().capture).toBe('x')
      expect(store.listening()).toBeNull()
      expect(store.isCustom()).toBe(true)
      expect(writes).toEqual(['{"capture":"x"}'])
    })
  })

  it('a key that cannot be bound changes nothing and the wait stands', () => {
    withStore(null, ({ store, writes }) => {
      store.startListening('capture')
      expect(store.commit('Escape')).toBeNull()
      expect(store.listening()).toBe('capture')
      expect(store.keymap().capture).toBe('c')
      expect(writes).toEqual([])
    })
  })

  it('a taken key reports the action it displaced', () => {
    withStore(null, ({ store }) => {
      store.startListening('capture')
      expect(store.commit('g')).toEqual({ overrides: { capture: 'g', gallery: 'c' }, displaced: 'gallery' })
      expect(store.keymap().gallery).toBe('c')
    })
  })

  it('cancelListening ends the wait without a change', () => {
    withStore(null, ({ store, writes }) => {
      store.startListening('stats')
      store.cancelListening()
      expect(store.listening()).toBeNull()
      expect(store.commit('k')).toBeNull()
      expect(writes).toEqual([])
    })
  })

  it('commit with nothing listening does nothing', () => {
    withStore(null, ({ store, writes }) => {
      expect(store.commit('k')).toBeNull()
      expect(writes).toEqual([])
    })
  })

  it('unbind leaves the action with no key; help refuses', () => {
    withStore(null, ({ store }) => {
      store.unbind('snapshot')
      expect(store.keymap().snapshot).toBeNull()
      expect(store.isCustom()).toBe(true)
      store.unbind('help')
      expect(store.keymap().help).toBe('?')
    })
  })

  it('reset is the defaults again, written as an empty difference', () => {
    withStore('{"capture":"x"}', ({ store, writes }) => {
      store.reset()
      expect(store.keymap().capture).toBe('c')
      expect(store.isCustom()).toBe(false)
      expect(writes).toEqual(['{}'])
    })
  })

  it('a storage that refuses writes keeps the change for the session', () => {
    createRoot((dispose) => {
      const store = createShortcutStore({
        get: () => null,
        set: () => {
          throw new Error('QuotaExceededError')
        },
      })
      store.startListening('capture')
      store.commit('x')
      expect(store.keymap().capture).toBe('x')
      dispose()
    })
  })

  it('the keymap is a memo: a reader re-runs only when the map changes', () => {
    withStore(null, ({ store }) => {
      let runs = 0
      const captured = createMemo(() => {
        runs += 1
        return store.keymap().capture
      })
      expect(captured()).toBe('c')
      expect(runs).toBe(1)
      // A row starting to listen is not a change to the map.
      store.startListening('capture')
      expect(captured()).toBe('c')
      expect(runs).toBe(1)
      store.commit('g')
      expect(captured()).toBe('g')
      expect(runs).toBe(2)
    })
  })
})

describe('shortcutStore singleton', () => {
  it('the app-wide store keeps its map in localStorage under its own key', () => {
    resetShortcutStoreForTests()
    localStorage.removeItem(SHORTCUTS_STORAGE_KEY)
    const store = shortcutStore()
    store.startListening('capture')
    store.commit('x')
    expect(localStorage.getItem(SHORTCUTS_STORAGE_KEY)).toBe('{"capture":"x"}')
    store.reset()
    expect(localStorage.getItem(SHORTCUTS_STORAGE_KEY)).toBe('{}')
    localStorage.removeItem(SHORTCUTS_STORAGE_KEY)
    resetShortcutStoreForTests()
  })
})
