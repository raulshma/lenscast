import { createMemo, createSignal } from 'solid-js'
import {
  applyRebind,
  applyUnbind,
  dropDefaults,
  parseKeymap,
  resolveKeymap,
  type KeymapOverrides,
  type RebindResult,
  type ShortcutAction,
} from './shortcuts'

// The remappable keymap (issue #41) — a persisted client preference in the
// uiMode / streamStatsOverlay shape: a pure parse of what storage holds, a
// lazy localStorage singleton, and a storage failure that keeps the change
// for the session. What a key may be and what a rebind does to the action
// that held it are lib/shortcuts' pure rules; this store only remembers.

export const SHORTCUTS_STORAGE_KEY = 'lenscast.shortcuts'

export interface ShortcutStoreDeps {
  get(): string | null
  set(value: string): void
}

export function createShortcutStore(deps: ShortcutStoreDeps) {
  const [overrides, setOverrides] = createSignal<KeymapOverrides>(parseKeymap(deps.get()))
  const [listeningFor, setListeningFor] = createSignal<ShortcutAction | null>(null)
  const keymap = createMemo(() => resolveKeymap(overrides()))
  const isCustom = createMemo(() => Object.keys(dropDefaults(overrides())).length > 0)

  function put(next: KeymapOverrides) {
    setOverrides(next)
    try {
      deps.set(JSON.stringify(next))
    } catch {
      // Storage failures (full, private mode) keep the new keys for this session.
    }
  }

  const store = {
    /** The whole keymap in force: every action's key, or null where it has none. */
    keymap,
    /** The action waiting for its key — the row the rebind listener answers — or null. */
    listening: listeningFor,
    /** True while anything differs from the defaults. */
    isCustom,
    startListening(action: ShortcutAction) {
      setListeningFor(action)
    },
    cancelListening() {
      setListeningFor(null)
    },
    /**
     * Binds `key` to the listening action and ends the wait. Null for a key
     * that cannot be bound: the wait stands, the caller says why.
     */
    commit(key: string): RebindResult | null {
      const action = listeningFor()
      if (!action) return null
      const result = applyRebind(overrides(), action, key)
      if (!result) return null
      put(result.overrides)
      setListeningFor(null)
      return result
    },
    unbind(action: ShortcutAction) {
      put(applyUnbind(overrides(), action))
    },
    reset() {
      put({})
    },
  }
  return store
}

export type ShortcutStore = ReturnType<typeof createShortcutStore>

function localStorageDeps(): ShortcutStoreDeps {
  return {
    get: () => (typeof localStorage !== 'undefined' ? localStorage.getItem(SHORTCUTS_STORAGE_KEY) : null),
    set: (value) => {
      if (typeof localStorage !== 'undefined') localStorage.setItem(SHORTCUTS_STORAGE_KEY, value)
    },
  }
}

let singleton: ShortcutStore | null = null

/** The app-wide keymap store; created lazily so importing in node tests is safe. */
export function shortcutStore() {
  if (!singleton) singleton = createShortcutStore(localStorageDeps())
  return singleton
}

/** Reset the module singleton between tests: the next call reads storage again. */
export function resetShortcutStoreForTests(): void {
  singleton = null
}
