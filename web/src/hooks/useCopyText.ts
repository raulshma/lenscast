import { createSignal, type Accessor } from 'solid-js'
import { flashLater } from '../lib/flashLater'
import { copyText, type CopyTextDeps } from '../lib/share'

export interface UseCopyTextOptions {
  /** How long the copied flash stays up. Default 1500 ms (the copy buttons' traditional flash). */
  ms?: number
  /** Clipboard primitive seams, forwarded to copyText. Absent = browser defaults. */
  deps?: CopyTextDeps
}

export interface UseCopyText {
  /** True while a successful copy's flash is showing. */
  copied: Accessor<boolean>
  /**
   * The flash slot's value: '' when idle, otherwise the key passed to the
   * successful copy (default 'copied'). Callers sharing one slot between
   * several buttons (StreamPreview's web/rtsp rows) pass their own key
   * and compare against it, so copying one row un-flashes the other.
   */
  value: Accessor<string>
  /**
   * Copy `text` (or its getter, resolved at copy time) through the shared
   * copyText ladder. On success ONLY, flashes `key` (default 'copied')
   * for the configured duration via flashLater. Resolves to the copy's
   * success so message-setting callers can map it to their own
   * copied/failed copy; the flash is a no-op for them if unused.
   */
  copy: (text: string | (() => string), key?: string) => Promise<boolean>
}

/**
 * The shared copy-button behavior: one copyText call plus a self-clearing
 * "copied" flash (built on flashLater, so the timer dies with the
 * component and a newer flash is never wiped by an older timer). Must be
 * called under a component owner, like flashLater itself.
 */
export function useCopyText(options: UseCopyTextOptions = {}): UseCopyText {
  const [value, setValue] = createSignal('')
  const flash = flashLater(setValue, options.ms ?? 1500)
  async function copy(text: string | (() => string), key = 'copied'): Promise<boolean> {
    const ok = await copyText(typeof text === 'function' ? text() : text, options.deps)
    if (ok) flash(key)
    return ok
  }
  return {
    copied: () => value() !== '',
    value,
    copy,
  }
}
