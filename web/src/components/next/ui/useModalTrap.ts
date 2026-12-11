import { createEffect, onCleanup } from 'solid-js'

const FOCUSABLE_SELECTOR =
  'button:not([disabled]), a[href], input:not([disabled]), select:not([disabled]), textarea:not([disabled]), [tabindex]:not([tabindex="-1"])'

export interface UseModalTrapOptions {
  /** While false the trap is fully disarmed (no lock, no listener). */
  active: () => boolean
  /** Called on Escape (unless a gate below blocks it). */
  onEscape: () => void
  /** Escape is ignored while true — ConfirmDialog's `busy`. Tab still traps. */
  escapeBlocked?: () => boolean
  /** The whole handler yields while true, Tab included — Drawer defers to a
   * modal scrim (`.nx-modal-scrim`) mounted above it. */
  trapBlocked?: () => boolean
  /** Drawer preventDefaults its Escape; ConfirmDialog does not. Default false. */
  preventDefaultOnEscape?: boolean
  /** Listener target, preserved per caller: Drawer `document`, ConfirmDialog
   * `window`. Default `document`. */
  target?: 'document' | 'window'
}

/**
 * The focus trap + scroll lock shared by Drawer and ConfirmDialog: captures
 * the previously focused element and the body's inline overflow, locks
 * scrolling, focuses the first focusable inside the container (microtask),
 * wraps Tab/Shift+Tab at the ends, routes Escape per the gates above, and on
 * cleanup removes the listener, restores the overflow, and refocuses the
 * captured element. Extracted verbatim from the two components' inline
 * copies; their divergences survive as the options above.
 */
export function useModalTrap(
  getContainer: () => HTMLElement | undefined,
  options: UseModalTrapOptions,
): void {
  createEffect(() => {
    if (!options.active()) return
    const previousFocus = document.activeElement instanceof HTMLElement ? document.activeElement : null
    const previousOverflow = document.body.style.overflow
    document.body.style.overflow = 'hidden'

    const focusable = () => Array.from(getContainer()?.querySelectorAll<HTMLElement>(FOCUSABLE_SELECTOR) ?? [])
    queueMicrotask(() => focusable()[0]?.focus())

    // The union target needs per-realm registration for the handler to type.
    const addKeyDown = (handler: (event: KeyboardEvent) => void) => {
      if (options.target === 'window') window.addEventListener('keydown', handler)
      else document.addEventListener('keydown', handler)
    }
    const removeKeyDown = (handler: (event: KeyboardEvent) => void) => {
      if (options.target === 'window') window.removeEventListener('keydown', handler)
      else document.removeEventListener('keydown', handler)
    }
    const onKeyDown = (event: KeyboardEvent) => {
      if (options.trapBlocked?.()) return
      if (event.key === 'Escape') {
        if (options.escapeBlocked?.()) return
        if (options.preventDefaultOnEscape) event.preventDefault()
        options.onEscape()
        return
      }
      if (event.key !== 'Tab') return
      const items = focusable()
      const first = items[0]
      const last = items[items.length - 1]
      if (!first || !last) return
      if (event.shiftKey && document.activeElement === first) {
        event.preventDefault()
        last.focus()
      } else if (!event.shiftKey && document.activeElement === last) {
        event.preventDefault()
        first.focus()
      }
    }
    addKeyDown(onKeyDown)

    onCleanup(() => {
      removeKeyDown(onKeyDown)
      document.body.style.overflow = previousOverflow
      if (previousFocus?.isConnected) previousFocus.focus({ preventScroll: true })
    })
  })
}
