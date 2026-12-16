import { onCleanup, onMount } from 'solid-js'
import { isEditableTarget, shortcutFor, type Keymap, type ShortcutAction } from '../lib/shortcuts'

/**
 * Handler per action. The `repeat` flag is the keydown's own: a held key
 * auto-repeats, which is a ramp for the stepping actions (issue #45's
 * gamma/volume — holding '2' keeps raising the gamma) and a flicker for a
 * toggle, so the toggle's handler stands down on a repeat itself.
 */
export type ShortcutHandlers = Partial<Record<ShortcutAction, (repeat?: boolean) => void>>

/**
 * The one global keydown listener behind the dashboard's keyboard shortcuts.
 * Every guard rule lives in the pure lib/shortcuts module (editable-target
 * focus, modifier keys, the key→action map); this hook only owns the
 * browser primitive and dispatches to the current handlers.
 *
 * `keymap` is the remappable map in force (lib/shortcutStore; the defaults
 * when none is given), read at each keypress so a rebind lands on the very
 * next key. `suspended` stands the listener down while it reads true — the
 * shortcuts overlay's rebind listener is waiting for a key, and that key
 * must not also fire the action it used to belong to.
 */
export function useKeyboardShortcuts(
  handlers: ShortcutHandlers,
  options: { enabled?: () => boolean; suspended?: () => boolean; keymap?: () => Keymap } = {},
) {
  function onKeyDown(e: KeyboardEvent) {
    if (options.enabled && !options.enabled()) return
    if (options.suspended?.()) return
    if (isEditableTarget(e.target as HTMLElement | null)) return
    const action = shortcutFor(e, options.keymap?.())
    if (!action) return
    const handler = handlers[action]
    if (!handler) return
    e.preventDefault()
    handler(e.repeat)
  }

  onMount(() => {
    document.addEventListener('keydown', onKeyDown)
    onCleanup(() => document.removeEventListener('keydown', onKeyDown))
  })
}
