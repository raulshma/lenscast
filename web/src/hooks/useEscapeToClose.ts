import { createEffect, onCleanup } from 'solid-js'

/**
 * Escape closes: the document-level keydown listener the gallery media
 * viewer (MediaViewer) and the shortcuts help (ShortcutsOverlay) each
 * registered verbatim — Escape preventDefaults and closes, every other key
 * passes through. Both mount only while open, so there is no active gate to
 * preserve: the listener lives exactly as long as the component does, and
 * the createEffect/onCleanup registration is the pair's own, moved here.
 * Callers whose Escape is guarded (the gallery's higher-overlay deferral,
 * the automation editor's picker/discard steps) keep their own listeners.
 */
export function useEscapeToClose(onClose: () => void): void {
  function handleKeyDown(e: KeyboardEvent) {
    if (e.key === 'Escape') {
      e.preventDefault()
      onClose()
    }
  }

  createEffect(() => {
    document.addEventListener('keydown', handleKeyDown)
    onCleanup(() => document.removeEventListener('keydown', handleKeyDown))
  })
}
