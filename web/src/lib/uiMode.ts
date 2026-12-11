import { createSignal } from 'solid-js'

// UI mode — the switch between the shipped console ('next') and the legacy
// dashboard ('classic'). The choice persists to localStorage so a refresh
// keeps the user where they were: an explicit stored 'classic' is honored,
// while anyone with no stored choice lands on the default below.
//
// The mode is a preference; the session's role outranks it (shellFor): a
// viewer session gets the viewer shell whatever is stored.

export type UiMode = 'classic' | 'next'

/** The shells the dispatcher can mount: the two UI modes, and the viewer shell (issue #40). */
export type Shell = UiMode | 'viewer'

/** The shipped default; 'classic' stays available as the legacy option. */
export const DEFAULT_UI_MODE: UiMode = 'next'

const STORAGE_KEY = 'lenscast.ui'

/** Anything but 'classic' is the default — an unknown value can never wedge the app. */
export function parseUiMode(raw: string | null): UiMode {
  return raw === 'classic' ? 'classic' : DEFAULT_UI_MODE
}

export function otherUiMode(mode: UiMode): UiMode {
  return mode === 'next' ? 'classic' : 'next'
}

/**
 * Which shell a session gets (issue #40). A viewer session is handed the
 * viewer shell whatever UI mode is stored — the role decides, not a
 * preference left in this browser by an operator's visit, and there is no
 * way back into either operator console from it. With auth off, or nobody
 * signed in, there is no viewer: the stored mode stands.
 */
export function shellFor(session: { isViewer: boolean; uiMode: UiMode }): Shell {
  if (session.isViewer) return 'viewer'
  return session.uiMode
}

export interface UiModeDeps {
  get(): string | null
  set(value: string): void
}

export function createUiMode(deps: UiModeDeps) {
  const [mode, setMode] = createSignal<UiMode>(parseUiMode(deps.get()))
  const store = {
    /** The current mode, as a reactive signal. */
    mode,
    set(next: UiMode) {
      try {
        deps.set(next)
      } catch {
        // Storage failures keep the switch working for this session.
      }
      setMode(next)
    },
    toggle() {
      store.set(otherUiMode(store.mode()))
    },
  }
  return store
}

function localStorageDeps(): UiModeDeps {
  return {
    get: () => (typeof localStorage !== 'undefined' ? localStorage.getItem(STORAGE_KEY) : null),
    set: (value) => {
      if (typeof localStorage !== 'undefined') localStorage.setItem(STORAGE_KEY, value)
    },
  }
}

let singleton: ReturnType<typeof createUiMode> | null = null

/** The app-wide UI-mode store; created lazily so importing in node tests is safe. */
export function uiModeStore() {
  if (!singleton) singleton = createUiMode(localStorageDeps())
  return singleton
}
