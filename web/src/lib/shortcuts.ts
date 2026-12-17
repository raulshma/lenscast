// Pure keyboard-shortcut mapping for the dashboard — the whip.ts pattern:
// the key→action table and every guard rule are plain functions over
// structural inputs, so vitest pins them without a DOM. The keymap is
// remappable (issue #41): DEFAULT_KEYMAP is what a browser with no stored
// choice gets, and a stored map is only the differences from it. The
// listeners live in hooks/useKeyboardShortcuts (dispatch) and
// ShortcutsOverlay (rebinding); lib/shortcutStore is the persisted state.

export type ShortcutAction =
  | 'capture'          // C — capture a photo
  | 'snapshot'         // S — download a high-res snapshot
  | 'toggle-web'       // W — start/stop the web stream
  | 'toggle-rtsp'      // R — start/stop the RTSP stream
  | 'toggle-rtmp'      // M — start/stop the RTMP push
  | 'cycle-player'     // P — cycle the player mode (H.264 → MJPEG → HLS)
  | 'toggle-fullscreen' // F — full screen on/off
  | 'stats'            // T — cycle the stream-stats overlay (auto → on → off)
  | 'gamma-down'       // 1 — preview gamma one step down (issue #45)
  | 'gamma-up'         // 2 — preview gamma one step up
  | 'gamma-reset'      // ` — preview gamma back to neutral
  | 'volume-down'      // - — live-audio volume one step down
  | 'volume-up'        // = — live-audio volume one step up
  | 'volume-mute'      // 0 — mute/unmute the live audio
  | 'gallery'          // G — open/close the gallery
  | 'search'           // / — focus the gallery search
  | 'toggle-ui'        // U — switch the classic / default UI
  | 'help'             // ? — show the shortcut overlay

/** Every action, in the help overlay's display order: each new one beside its kin. */
export const SHORTCUT_ACTIONS: ReadonlyArray<ShortcutAction> = [
  'capture',
  'snapshot',
  'toggle-web',
  'toggle-rtsp',
  'toggle-rtmp',
  'cycle-player',
  'toggle-fullscreen',
  'stats',
  'gamma-down',
  'gamma-up',
  'gamma-reset',
  'volume-down',
  'volume-up',
  'volume-mute',
  'gallery',
  'search',
  'toggle-ui',
  'help',
]

/**
 * The default keys, as `event.key` reports them lower-cased ('?' is
 * shift+/ on most layouts, so shift is not part of any binding).
 */
export const DEFAULT_KEYMAP: Readonly<Record<ShortcutAction, string>> = {
  capture: 'c',
  snapshot: 's',
  'toggle-web': 'w',
  'toggle-rtsp': 'r',
  'toggle-rtmp': 'm',
  'cycle-player': 'p',
  'toggle-fullscreen': 'f',
  stats: 't',
  // Issue #45's defaults. Volume up is '=' — the unshifted key — not '+'
  // (shift+'=' on most layouts), so the pair reads -/= without reaching for
  // Shift. Every one is remappable in the overlay like the rest.
  'gamma-down': '1',
  'gamma-up': '2',
  'gamma-reset': '`',
  'volume-down': '-',
  'volume-up': '=',
  'volume-mute': '0',
  gallery: 'g',
  search: '/',
  'toggle-ui': 'u',
  help: '?',
}

/** A whole keymap, every action accounted for: a key, or null for "no key". */
export type Keymap = Readonly<Record<ShortcutAction, string | null>>

/** What is stored on top of the defaults: an absent action keeps its default key, null is unbound. */
export type KeymapOverrides = Partial<Record<ShortcutAction, string | null>>

/** A key as it is stored and compared: one character, lower-cased. Longer names pass through. */
export function normalizeKey(key: string): string {
  return key.length === 1 ? key.toLowerCase() : key
}

/**
 * The keys a shortcut may be tied to: one printable character and no
 * whitespace. That single rule keeps out everything the browser or the page
 * needs for itself — Escape, Enter, Tab, Backspace, Space, the arrows and
 * the F-keys all report a multi-character name or whitespace — while every
 * letter of every keyboard layout stays bindable.
 */
export function isBindableKey(key: string): boolean {
  return key.length === 1 && key > ' '
}

/** A key for display: a letter in upper case, everything else as it is ('?', '/'). */
export function keyLabel(key: string): string {
  return key.length === 1 ? key.toUpperCase() : key
}

export interface KeyEventLike {
  key: string
  ctrlKey?: boolean
  altKey?: boolean
  metaKey?: boolean
  shiftKey?: boolean
  /** KeyboardEvent.isComposing — an IME composition is under way. */
  isComposing?: boolean
}

function owns(action: ShortcutAction, key: string): boolean {
  return Object.prototype.hasOwnProperty.call(DEFAULT_KEYMAP, action) && DEFAULT_KEYMAP[action] === key
}

/**
 * The overrides a map may actually hold, whatever was read: one key belongs
 * to one action, and the first claim in display order keeps it. Pass 1
 * takes the explicit entries — an unknown action, an unbindable key or a
 * second claim on a taken key is noise and falls back to the default;
 * `help` can change its key but never lose it, or the overlay that is the
 * only way back to this list could become unreachable. Pass 2 gives an
 * untouched action whose default was just claimed to somebody else no key
 * at all — rather than two actions on one key. Help's own default is the
 * one key a map cannot take while leaving help on it: such a claim is
 * dropped, and the claimant falls back like any other.
 */
export function sanitizeKeymap(raw: unknown): KeymapOverrides {
  const entries = raw !== null && typeof raw === 'object' && !Array.isArray(raw)
    ? (raw as Record<string, unknown>)
    : {}
  const taken = new Set<string>()
  const kept: KeymapOverrides = {}
  for (const action of SHORTCUT_ACTIONS) {
    if (!Object.prototype.hasOwnProperty.call(entries, action)) continue
    const value = entries[action]
    const key = typeof value === 'string' ? normalizeKey(value) : ''
    if (typeof value === 'string' && isBindableKey(key) && !taken.has(key)) {
      kept[action] = key
      taken.add(key)
    } else if (value === null && action !== 'help') {
      kept[action] = null
    }
  }
  // Help is the last claim in display order, so a map that leaves it
  // standing on its default would otherwise share that key with whoever
  // claimed it first — and dispatch answers the earlier action, leaving
  // help with a dead key.
  if (!Object.prototype.hasOwnProperty.call(kept, 'help') && taken.has(DEFAULT_KEYMAP.help)) {
    for (const action of SHORTCUT_ACTIONS) {
      if (kept[action] === DEFAULT_KEYMAP.help) delete kept[action]
    }
  }
  for (const action of SHORTCUT_ACTIONS) {
    if (Object.prototype.hasOwnProperty.call(kept, action)) continue
    const key = DEFAULT_KEYMAP[action]
    if (taken.has(key)) {
      if (action !== 'help') kept[action] = null
    } else {
      taken.add(key)
    }
  }
  return kept
}

/** The stored map — JSON, or anything at all: what cannot be read is no change. */
export function parseKeymap(raw: string | null): KeymapOverrides {
  if (!raw) return {}
  try {
    return sanitizeKeymap(JSON.parse(raw))
  } catch {
    return {}
  }
}

/** Overrides with the entries that only repeat a default dropped, so storage holds the differences alone. */
export function dropDefaults(overrides: KeymapOverrides): KeymapOverrides {
  const kept: KeymapOverrides = {}
  for (const action of SHORTCUT_ACTIONS) {
    if (!Object.prototype.hasOwnProperty.call(overrides, action)) continue
    const value = overrides[action] as string | null
    if (value === null || !owns(action, value)) kept[action] = value
  }
  return kept
}

/** The whole keymap a set of overrides means. */
export function resolveKeymap(overrides: KeymapOverrides = {}): Keymap {
  const kept = sanitizeKeymap(overrides)
  const keymap = {} as Record<ShortcutAction, string | null>
  for (const action of SHORTCUT_ACTIONS) {
    const claimed: string | null | undefined = Object.prototype.hasOwnProperty.call(kept, action)
      ? kept[action]
      : undefined
    keymap[action] = claimed === undefined ? DEFAULT_KEYMAP[action] : claimed
  }
  return keymap
}

/** The action a key fires under this keymap, or null. */
export function actionForKey(keymap: Keymap, eventKey: string): ShortcutAction | null {
  const key = normalizeKey(eventKey)
  for (const action of SHORTCUT_ACTIONS) {
    if (keymap[action] === key) return action
  }
  return null
}

/**
 * The event→action mapping, or null when no shortcut applies. Modifier keys
 * (ctrl/alt/meta) never fire — those belong to the browser and OS (Ctrl+R
 * must reload, Cmd+S must save) — while shift is allowed because '?' is
 * shift+'/' by construction. No keymap given: the defaults.
 */
export function shortcutFor(event: KeyEventLike, keymap: Keymap = DEFAULT_KEYMAP): ShortcutAction | null {
  if (event.ctrlKey || event.altKey || event.metaKey) return null
  return actionForKey(keymap, event.key)
}

export interface RebindResult {
  overrides: KeymapOverrides
  /** The action that held the key before, if it was another one — it has moved (or lost its key). */
  displaced: ShortcutAction | null
}

/**
 * Rebind `action` to `key` — a trade, never a silent theft: the key's
 * previous owner takes over the key `action` is giving up, or loses its own
 * if `action` had none to hand over. So the operator who puts Capture on G
 * finds the gallery on C, not gone. Help never loses its key: with nothing
 * to hand over it takes the one `action` was unbound from, and where even
 * that is taken the rebind is refused. Returns null for a key that cannot
 * be bound; the caller keeps waiting for one that can.
 */
export function applyRebind(overrides: KeymapOverrides, action: ShortcutAction, rawKey: string): RebindResult | null {
  const key = normalizeKey(rawKey)
  if (!isBindableKey(key)) return null
  const before = resolveKeymap(overrides)
  const displaced = actionForKey(before, key)
  const next: KeymapOverrides = { ...before, [action]: key }
  if (displaced && displaced !== action) {
    next[displaced] = before[action] ?? (displaced === 'help' ? DEFAULT_KEYMAP[action] : null)
  }
  const result = dropDefaults(sanitizeKeymap(next))
  // The sanitize pass drops a claim it cannot keep (help's spare key was
  // taken): then nothing was bound, and saying so beats storing a rebind
  // that did not happen.
  if (resolveKeymap(result)[action] !== key) return null
  return { overrides: result, displaced: displaced === action ? null : displaced }
}

/** `action` loses its key. `help` refuses: it must stay reachable. */
export function applyUnbind(overrides: KeymapOverrides, action: ShortcutAction): KeymapOverrides {
  if (action === 'help') return overrides
  return dropDefaults(sanitizeKeymap({ ...resolveKeymap(overrides), [action]: null }))
}

export type RebindVerdict =
  | { kind: 'wait' }
  | { kind: 'cancel' }
  | { kind: 'modifier' }
  | { kind: 'key'; key: string }

/**
 * What the rebind listener does with a keydown while a row waits for its
 * key. A bare modifier, a composing IME's events and the IME's own key are
 * no answer yet — the hand is still on its way to the key it means; Escape
 * cancels; Ctrl/Alt/Meta with a key is refused as it is in dispatch; and
 * any other key is the answer, bindable or not.
 */
export function rebindVerdict(event: KeyEventLike): RebindVerdict {
  if (event.isComposing || event.key === 'Process' || event.key === 'Shift' || event.key === 'Control'
    || event.key === 'Alt' || event.key === 'Meta') {
    return { kind: 'wait' }
  }
  if (event.key === 'Escape') return { kind: 'cancel' }
  if (event.ctrlKey || event.altKey || event.metaKey) return { kind: 'modifier' }
  return { kind: 'key', key: event.key }
}

/**
 * The focus guard: shortcuts must never fire while the user is typing.
 * Structural input so tests pass a plain object — tagName is the uppercase
 * HTML tag name, isContentEditable the DOM property.
 */
export function isEditableTarget(target: { tagName?: unknown; isContentEditable?: unknown } | null | undefined): boolean {
  if (!target) return false
  const tag = typeof target.tagName === 'string' ? target.tagName.toUpperCase() : ''
  return tag === 'INPUT' || tag === 'TEXTAREA' || tag === 'SELECT' || target.isContentEditable === true
}
