import { createSignal } from 'solid-js'

/**
 * The full-screen bridge (issue #41): the F key asks, the mounted preview
 * answers. The keymap's handler runs in App, where no preview is in scope,
 * and the full-screen hook lives inside StreamPreview; this module-level
 * store (the pipStore pattern) is where they meet. A request is a counter,
 * never a boolean — two presses are two toggles, and nothing has to remember
 * to put a flag back. With no preview mounted a request simply goes
 * unanswered. The preview reports its full-screen state back the same way,
 * so the rest of the app knows when only what is inside the container shows.
 */
const [requests, setRequests] = createSignal(0)
const [active, setActive] = createSignal(false)

/** How many toggles have been asked for since the app loaded. */
export function fullscreenRequests(): number {
  return requests()
}

export function requestFullscreenToggle(): void {
  setRequests((count) => count + 1)
}

/** True while the mounted preview is in full screen. */
export function previewFullscreenActive(): boolean {
  return active()
}

export function setPreviewFullscreenActive(value: boolean): void {
  setActive(value)
}

/** Reset the module singleton between tests. */
export function resetFullscreenBridgeForTests(): void {
  setRequests(0)
  setActive(false)
}
