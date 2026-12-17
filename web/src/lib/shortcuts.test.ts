import { describe, expect, it } from 'vitest'
import {
  DEFAULT_KEYMAP,
  SHORTCUT_ACTIONS,
  actionForKey,
  applyRebind,
  applyUnbind,
  dropDefaults,
  isBindableKey,
  isEditableTarget,
  keyLabel,
  normalizeKey,
  parseKeymap,
  rebindVerdict,
  resolveKeymap,
  sanitizeKeymap,
  shortcutFor,
  type ShortcutAction,
} from './shortcuts'

describe('the default keymap', () => {
  it('gives every action its key, and issue #41 its three: M for RTMP, U for the UI switch, F for full screen', () => {
    expect(Object.keys(DEFAULT_KEYMAP).sort()).toEqual([...SHORTCUT_ACTIONS].sort())
    expect(DEFAULT_KEYMAP).toMatchObject({
      capture: 'c', snapshot: 's', 'toggle-web': 'w', 'toggle-rtsp': 'r', 'toggle-rtmp': 'm',
      'cycle-player': 'p', 'toggle-fullscreen': 'f', stats: 't', gallery: 'g', search: '/',
      'toggle-ui': 'u', help: '?',
      // Issue #45: 1/2/` for gamma, -/=/0 for volume ('=' is the unshifted
      // key; '+' would need Shift).
      'gamma-down': '1', 'gamma-up': '2', 'gamma-reset': '`',
      'volume-down': '-', 'volume-up': '=', 'volume-mute': '0',
    })
  })

  it('has no two actions on one key', () => {
    const keys = SHORTCUT_ACTIONS.map((action) => DEFAULT_KEYMAP[action])
    expect(new Set(keys).size).toBe(keys.length)
  })

  it('lists the actions in display order, help last', () => {
    expect(SHORTCUT_ACTIONS[0]).toBe('capture')
    expect(SHORTCUT_ACTIONS.at(-1)).toBe('help')
  })
})

describe('shortcutFor', () => {
  it('maps each default key to its action', () => {
    for (const [key, action] of [
      ['c', 'capture'], ['s', 'snapshot'], ['w', 'toggle-web'], ['r', 'toggle-rtsp'], ['m', 'toggle-rtmp'],
      ['p', 'cycle-player'], ['f', 'toggle-fullscreen'], ['t', 'stats'], ['g', 'gallery'], ['/', 'search'],
      ['u', 'toggle-ui'], ['?', 'help'],
      ['1', 'gamma-down'], ['2', 'gamma-up'], ['`', 'gamma-reset'],
      ['-', 'volume-down'], ['=', 'volume-up'], ['0', 'volume-mute'],
    ] as const) {
      expect(shortcutFor({ key }), key).toBe<ShortcutAction>(action)
    }
  })

  it('is case-insensitive (CapsLock and Shift+letter still fire)', () => {
    expect(shortcutFor({ key: 'G' })).toBe<ShortcutAction>('gallery')
    expect(shortcutFor({ key: 'C' })).toBe<ShortcutAction>('capture')
    expect(shortcutFor({ key: 'M' })).toBe<ShortcutAction>('toggle-rtmp')
  })

  it('never fires while ctrl/alt/meta are held — the browser and OS keep those', () => {
    expect(shortcutFor({ key: 'r', ctrlKey: true })).toBeNull()
    expect(shortcutFor({ key: 's', metaKey: true })).toBeNull()
    expect(shortcutFor({ key: 'w', altKey: true })).toBeNull()
    // Shift is allowed: '?' is shift+'/' by construction.
    expect(shortcutFor({ key: '?', shiftKey: true })).toBe<ShortcutAction>('help')
  })

  it('returns null for unmapped keys', () => {
    expect(shortcutFor({ key: 'x' })).toBeNull()
    expect(shortcutFor({ key: 'Escape' })).toBeNull()
    expect(shortcutFor({ key: 'Enter' })).toBeNull()
    // The old beta default: '+' (shift+'=') is unbound now that '=' is volume up.
    expect(shortcutFor({ key: '+' })).toBeNull()
  })

  it('follows the keymap it is given: a remapped key fires its new action and nothing fires its old one', () => {
    const keymap = resolveKeymap(applyRebind({}, 'capture', 'x')!.overrides)
    expect(shortcutFor({ key: 'x' }, keymap)).toBe('capture')
    expect(shortcutFor({ key: 'c' }, keymap)).toBeNull()
    // The gallery gave its key up in a trade: the gallery is on the old key.
    const traded = resolveKeymap(applyRebind({}, 'capture', 'g')!.overrides)
    expect(shortcutFor({ key: 'g' }, traded)).toBe('capture')
    expect(shortcutFor({ key: 'c' }, traded)).toBe('gallery')
  })

  it('an unbound action does not fire', () => {
    const keymap = resolveKeymap(applyUnbind({}, 'snapshot'))
    expect(keymap.snapshot).toBeNull()
    expect(shortcutFor({ key: 's' }, keymap)).toBeNull()
  })
})

describe('isEditableTarget', () => {
  it('blocks the typing surfaces', () => {
    expect(isEditableTarget({ tagName: 'INPUT' })).toBe(true)
    expect(isEditableTarget({ tagName: 'TEXTAREA' })).toBe(true)
    expect(isEditableTarget({ tagName: 'SELECT' })).toBe(true)
    expect(isEditableTarget({ tagName: 'DIV', isContentEditable: true })).toBe(true)
  })

  it('is case-insensitive on the tag name (SVG elements report lowercase in some engines)', () => {
    expect(isEditableTarget({ tagName: 'input' })).toBe(true)
  })

  it('allows everything else, including missing targets', () => {
    expect(isEditableTarget({ tagName: 'BODY' })).toBe(false)
    expect(isEditableTarget({ tagName: 'BUTTON' })).toBe(false)
    expect(isEditableTarget({ tagName: 'DIV' })).toBe(false)
    expect(isEditableTarget(null)).toBe(false)
    expect(isEditableTarget(undefined)).toBe(false)
  })
})

// ── The remappable keymap (issue #41) ──────────────────────────────────────

describe('keys a shortcut may take', () => {
  it('is one printable character, whatever the layout', () => {
    for (const key of ['c', 'Z', '?', '/', '1', '-', '.', 'é', 'ß', 'ф', '日']) {
      expect(isBindableKey(key), key).toBe(true)
    }
  })

  it('refuses what the browser or the page needs: whitespace, named keys, chords written as text', () => {
    for (const key of ['', ' ', 'Escape', 'Enter', 'Tab', 'Backspace', 'Delete', 'ArrowUp', 'F5', 'Dead', 'Unidentified', 'Process', 'Ctrl+S', 'ab', '😀']) {
      expect(isBindableKey(key), key).toBe(false)
    }
  })

  it('a key is stored lower-cased and shown upper-cased; longer names pass through both', () => {
    expect(normalizeKey('G')).toBe('g')
    expect(normalizeKey('É')).toBe('é')
    expect(normalizeKey('Enter')).toBe('Enter')
    expect(keyLabel('c')).toBe('C')
    expect(keyLabel('?')).toBe('?')
    expect(keyLabel('é')).toBe('É')
  })
})

describe('sanitizeKeymap', () => {
  it('keeps a well-formed map and drops unknown actions and unbindable keys', () => {
    expect(sanitizeKeymap({ capture: 'x', nope: 'y', gallery: 'Enter', search: 'q' })).toEqual({ capture: 'x', search: 'q' })
  })

  it('one key, one action: the first claim in display order keeps it', () => {
    expect(sanitizeKeymap({ stats: 'k', gallery: 'k' })).toEqual({ stats: 'k' })
  })

  it('an untouched action whose default was claimed is left with no key', () => {
    // Capture takes the gallery's G by hand, and says nothing about the gallery.
    expect(sanitizeKeymap({ capture: 'g' })).toEqual({ capture: 'g', gallery: null })
  })

  it('help can move but never loses its key', () => {
    expect(sanitizeKeymap({ help: null })).toEqual({})
    // G is given to help by a hand-edited map: the gallery goes without, help keeps a key.
    const kept = sanitizeKeymap({ help: 'g' })
    expect(kept).toEqual({ help: 'g', gallery: null })
    expect(resolveKeymap(kept).help).toBe('g')
  })

  it("help's default cannot be claimed by a map that leaves help standing on it", () => {
    // A hand-edited map gives '?' to capture and says nothing about help.
    // Before, capture kept '?' and help fell back to its default — two
    // actions on one key, and dispatch answered the earlier one.
    const kept = sanitizeKeymap({ capture: '?' })
    expect(kept).toEqual({})
    const keymap = resolveKeymap(kept)
    expect(keymap.capture).toBe('c')
    expect(keymap.help).toBe('?')
    expect(actionForKey(keymap, '?')).toBe('help')
  })

  it("a map that moves help may give its default away", () => {
    expect(sanitizeKeymap({ help: 'h', capture: '?' })).toEqual({ help: 'h', capture: '?' })
  })

  it('every map it reads resolves to one key per action, and help always holds one', () => {
    const keys = ['?', 'c', 'g', 'h', null, 'Enter', 7]
    // Every hand-edited map over two actions at a time, plus the single ones.
    const maps: Record<string, unknown>[] = [{}]
    for (const action of SHORTCUT_ACTIONS) {
      for (const key of keys) maps.push({ [action]: key })
      for (const other of SHORTCUT_ACTIONS) {
        for (const key of keys) maps.push({ [action]: key, [other]: key === null ? 'h' : key })
      }
    }
    for (const map of maps) {
      const keymap = resolveKeymap(sanitizeKeymap(map))
      const taken = SHORTCUT_ACTIONS.map((action) => keymap[action]).filter((claim) => claim !== null)
      expect(taken, JSON.stringify(map)).toHaveLength(new Set(taken).size)
      expect(keymap.help, JSON.stringify(map)).not.toBeNull()
      for (const action of SHORTCUT_ACTIONS) {
        if (keymap[action] !== null) expect(actionForKey(keymap, keymap[action]!), JSON.stringify(map)).toBe(action)
      }
    }
  })

  it('reads anything at all', () => {
    expect(sanitizeKeymap(null)).toEqual({})
    expect(sanitizeKeymap('capture')).toEqual({})
    expect(sanitizeKeymap(['capture'])).toEqual({})
    expect(sanitizeKeymap({ capture: 7, gallery: false, stats: null })).toEqual({ stats: null })
  })

  it('ignores inherited properties', () => {
    expect(sanitizeKeymap(Object.create({ capture: 'x' }))).toEqual({})
  })
})

describe('parseKeymap', () => {
  it('reads the stored JSON, and nothing else', () => {
    expect(parseKeymap('{"capture":"g","gallery":"c"}')).toEqual({ capture: 'g', gallery: 'c' })
    expect(parseKeymap(null)).toEqual({})
    expect(parseKeymap('')).toEqual({})
  })

  it('corrupt storage is no change, never a broken app', () => {
    expect(parseKeymap('{not json')).toEqual({})
    expect(parseKeymap('42')).toEqual({})
  })

  it('round-trips what applyRebind writes', () => {
    const stored = JSON.stringify(applyRebind({}, 'toggle-rtmp', 'k')!.overrides)
    expect(parseKeymap(stored)).toEqual({ 'toggle-rtmp': 'k' })
  })
})

describe('dropDefaults and resolveKeymap', () => {
  it('storage holds the differences alone', () => {
    expect(dropDefaults({ capture: 'c', gallery: 'x', stats: null })).toEqual({ gallery: 'x', stats: null })
    expect(dropDefaults({})).toEqual({})
  })

  it('no overrides is the default keymap', () => {
    expect(resolveKeymap({})).toEqual(DEFAULT_KEYMAP)
    expect(resolveKeymap()).toEqual(DEFAULT_KEYMAP)
  })

  it('resolves overrides over the defaults and keeps an unbound action unbound', () => {
    const keymap = resolveKeymap({ capture: 'x', snapshot: null })
    expect(keymap.capture).toBe('x')
    expect(keymap.snapshot).toBeNull()
    expect(keymap.gallery).toBe('g')
  })
})

describe('applyRebind', () => {
  it('puts a free key on the action and stores only that', () => {
    expect(applyRebind({}, 'capture', 'x')).toEqual({ overrides: { capture: 'x' }, displaced: null })
  })

  it('normalizes the key it is given', () => {
    expect(applyRebind({}, 'capture', 'X')!.overrides).toEqual({ capture: 'x' })
  })

  it('a taken key is a trade: the previous owner moves to the key being given up', () => {
    expect(applyRebind({}, 'capture', 'g')).toEqual({ overrides: { capture: 'g', gallery: 'c' }, displaced: 'gallery' })
  })

  it('the previous owner loses its key when the action had none to hand over', () => {
    const unbound = applyUnbind({}, 'capture')
    expect(applyRebind(unbound, 'capture', 'g')).toEqual({ overrides: { capture: 'g', gallery: null }, displaced: 'gallery' })
  })

  it('trading back leaves storage empty again', () => {
    const traded = applyRebind({}, 'capture', 'g')!.overrides
    // The gallery still moved (C → G), so it is still reported as displaced.
    expect(applyRebind(traded, 'capture', 'c')).toEqual({ overrides: {}, displaced: 'gallery' })
    expect(applyRebind(traded, 'gallery', 'g')!.overrides).toEqual({})
  })

  it('a three-way shuffle keeps every action on exactly one key', () => {
    const first = applyRebind({}, 'capture', 'g')!.overrides
    const second = applyRebind(first, 'stats', 'g')!
    expect(second.overrides).toEqual({ capture: 't', gallery: 'c', stats: 'g' })
    expect(second.displaced).toBe('capture')
  })

  it('help is displaced like any other action — onto the key being given up, never onto nothing', () => {
    expect(applyRebind({}, 'capture', '?')).toEqual({ overrides: { capture: '?', help: 'c' }, displaced: 'help' })
  })

  it("every rebind leaves one key per action, and help a key of its own", () => {
    // Unbind everything but help in turn, then walk each through the keys.
    let overrides: ReturnType<typeof applyUnbind> = {}
    for (const action of SHORTCUT_ACTIONS) {
      if (action !== 'help') overrides = applyUnbind(overrides, action)
    }
    for (const action of SHORTCUT_ACTIONS) {
      for (const key of ['?', 'c', 'g', '/', 'h', '?', 'c']) {
        const result = applyRebind(overrides, action, key)
        if (result) overrides = result.overrides
        const keymap = resolveKeymap(overrides)
        const taken = SHORTCUT_ACTIONS.map((which) => keymap[which]).filter((claim) => claim !== null)
        expect(new Set(taken).size, `${action} → ${key}`).toBe(taken.length)
        expect(keymap.help, `${action} → ${key}`).not.toBeNull()
        if (result) expect(keymap[action], `${action} → ${key}`).toBe(key)
      }
    }
  })

  it("an unbound action taking help's key hands help the key it was unbound from", () => {
    const unbound = applyUnbind({}, 'capture')
    expect(applyRebind(unbound, 'capture', '?')).toEqual({ overrides: { capture: '?', help: 'c' }, displaced: 'help' })
  })

  it("an unbound action is refused help's key when even its own default is taken", () => {
    // Capture is unbound and its C belongs to the snapshot: help has nowhere
    // to go, so nothing is bound and the wait stands — never two on one key.
    const overrides = applyUnbind(applyRebind({}, 'snapshot', 'c')!.overrides, 'capture')
    expect(applyRebind(overrides, 'capture', '?')).toBeNull()
    // Any other owner simply loses its key, as it always did.
    expect(applyRebind(overrides, 'capture', 'g')).toEqual({ overrides: { capture: 'g', snapshot: 'c', gallery: null }, displaced: 'gallery' })
  })

  it('rebinding to the key the action already has changes nothing', () => {
    expect(applyRebind({}, 'capture', 'c')).toEqual({ overrides: {}, displaced: null })
  })

  it('refuses a key that cannot be bound', () => {
    expect(applyRebind({}, 'capture', 'Escape')).toBeNull()
    expect(applyRebind({}, 'capture', ' ')).toBeNull()
  })

  it('every result is a map one key can serve once', () => {
    let overrides = {}
    for (const key of ['k', 'g', '?', 'c', 'k', '/']) {
      overrides = applyRebind(overrides, 'toggle-rtmp', key)!.overrides
      const taken = SHORTCUT_ACTIONS.map((action) => resolveKeymap(overrides)[action]).filter((claim) => claim !== null)
      expect(new Set(taken).size, key).toBe(taken.length)
    }
  })
})

describe('applyUnbind', () => {
  it('leaves the action with no key', () => {
    expect(applyUnbind({}, 'snapshot')).toEqual({ snapshot: null })
    expect(applyUnbind({ capture: 'g', gallery: 'c' }, 'gallery')).toEqual({ capture: 'g', gallery: null })
  })

  it('help refuses', () => {
    expect(applyUnbind({}, 'help')).toEqual({})
  })
})

describe('rebindVerdict', () => {
  it('waits through a bare modifier and an IME composition', () => {
    for (const key of ['Shift', 'Control', 'Alt', 'Meta']) {
      expect(rebindVerdict({ key }), key).toEqual({ kind: 'wait' })
    }
    expect(rebindVerdict({ key: 'Process' })).toEqual({ kind: 'wait' })
    expect(rebindVerdict({ key: 'k', isComposing: true })).toEqual({ kind: 'wait' })
  })

  it('Escape cancels', () => {
    expect(rebindVerdict({ key: 'Escape' })).toEqual({ kind: 'cancel' })
  })

  it('a chord with ctrl/alt/meta is refused, as dispatch refuses it', () => {
    expect(rebindVerdict({ key: 's', ctrlKey: true })).toEqual({ kind: 'modifier' })
    expect(rebindVerdict({ key: 's', metaKey: true })).toEqual({ kind: 'modifier' })
    // Shift is part of the character, not a chord: it is the key that answers.
    expect(rebindVerdict({ key: 'G', shiftKey: true })).toEqual({ kind: 'key', key: 'G' })
  })

  it('any other key is the answer, bindable or not', () => {
    expect(rebindVerdict({ key: 'k' })).toEqual({ kind: 'key', key: 'k' })
    expect(rebindVerdict({ key: 'Enter' })).toEqual({ kind: 'key', key: 'Enter' })
  })
})

describe('actionForKey', () => {
  it('is the lookup dispatch uses, case-insensitive, and null when nobody holds the key', () => {
    expect(actionForKey(DEFAULT_KEYMAP, 'F')).toBe('toggle-fullscreen')
    expect(actionForKey(DEFAULT_KEYMAP, 'x')).toBeNull()
    expect(actionForKey({ ...DEFAULT_KEYMAP, capture: null }, 'c')).toBeNull()
  })
})
