import { PLAYER_LADDER, nextPlayerMode, type PlayerMode } from '../video/playerLadder'

// The remembered preview stream (issue #41): the rung the operator last
// chose for themselves — the P key or the player button — kept in this
// browser so the next visit starts there. Only an explicit choice is
// remembered: the ladder's own moves (a rung that gave up, the zone editor's
// switch to MJPEG and back) are this session's business and never reach
// storage, so one bad evening for WebRTC does not demote every visit after
// it. And a preference is not a promise — a browser that cannot run the
// remembered rung starts on the best one it can (initialPlayerMode).
//
// The live rung itself is useAppState's one preview-mode signal; this module
// is only what outlives the session, in the uiMode store's shape.

export const PLAYER_MODE_STORAGE_KEY = 'lenscast.playerMode'

/** The remembered choice, or null: anything but a rung of the ladder is no choice. */
export function parsePlayerMode(raw: string | null): PlayerMode | null {
  return PLAYER_LADDER.includes(raw as PlayerMode) ? (raw as PlayerMode) : null
}

/** What this browser can run of the ladder — the rungs with a hard requirement. MJPEG asks nothing. */
export interface PlayerSupport {
  whep: boolean
  h264: boolean
  hls: boolean
}

/** The best rung this browser can start on: the ladder's own first choice. */
export function bestPlayerMode(support: PlayerSupport): PlayerMode {
  return nextPlayerMode('mjpeg', !support.whep, !support.h264, false, support.hls)
}

/** The rung to start on: the remembered choice where this browser can still run it, else the best one. */
export function initialPlayerMode(remembered: PlayerMode | null, support: PlayerSupport): PlayerMode {
  if (remembered === null) return bestPlayerMode(support)
  const runnable: Record<PlayerMode, boolean> = { whep: support.whep, h264: support.h264, mjpeg: true, hls: support.hls }
  return runnable[remembered] ? remembered : bestPlayerMode(support)
}

export interface PlayerModeDeps {
  get(): string | null
  set(value: string): void
}

export function createPlayerModePrefs(deps: PlayerModeDeps) {
  let remembered = parsePlayerMode(deps.get())
  return {
    /** The rung remembered for this browser, or null when none is. */
    remembered: () => remembered,
    remember(mode: PlayerMode) {
      remembered = mode
      try {
        deps.set(mode)
      } catch {
        // Storage failures (full, private mode) keep the choice for this session.
      }
    },
  }
}

function localStorageDeps(): PlayerModeDeps {
  return {
    get: () => (typeof localStorage !== 'undefined' ? localStorage.getItem(PLAYER_MODE_STORAGE_KEY) : null),
    set: (value) => {
      if (typeof localStorage !== 'undefined') localStorage.setItem(PLAYER_MODE_STORAGE_KEY, value)
    },
  }
}

let singleton: ReturnType<typeof createPlayerModePrefs> | null = null

/** The app-wide store; created lazily so importing in node tests is safe. */
export function playerModeStore() {
  if (!singleton) singleton = createPlayerModePrefs(localStorageDeps())
  return singleton
}

/** Reset the module singleton between tests: the next call reads storage again. */
export function resetPlayerModeStoreForTests(): void {
  singleton = null
}
