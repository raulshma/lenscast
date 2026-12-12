import { onCleanup, onMount } from 'solid-js'
import { isEditableTarget, shortcutFor, type Keymap, type ShortcutAction } from '../lib/shortcuts'

export type ShortcutHandlers = Partial<Record<ShortcutAction, () => void>>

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
    handler()
  }

  onMount(() => {
    document.addEventListener('keydown', onKeyDown)
    onCleanup(() => document.removeEventListener('keydown', onKeyDown))
  })
}
