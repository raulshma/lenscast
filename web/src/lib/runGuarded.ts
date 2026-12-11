/**
 * The one busy-guard choreography every guarded action shares: refuse while
 * read-only or already busy, latch busy, run the optional start hook, await
 * the action, route any failure to the optional error hook (absent = swallow,
 * the deterrence/security verdict), and always release the latch. Callers
 * that surface failures (push) pass `onStart`/`onError` to map them onto
 * their own message slot; the helper itself stays wording-free.
 */
export interface RunGuardedOptions {
  /** Re-entrancy latch: while it reads true, actions are refused. */
  busy: () => boolean
  setBusy: (value: boolean) => void
  /** Optional gate (e.g. a viewer session); absent never blocks. Read before `busy`. */
  readOnly?: () => boolean
  /** Runs after the latch is set, before the action (e.g. clearing a stale message). */
  onStart?: () => void
  /** Receives the action's thrown/rejected value; absent swallows it. */
  onError?: (error: unknown) => void
}

export async function runGuarded(
  options: RunGuardedOptions,
  action: () => Promise<unknown>,
): Promise<void> {
  if (options.readOnly?.() || options.busy()) return
  options.setBusy(true)
  try {
    options.onStart?.()
    await action()
  } catch (error) {
    options.onError?.(error)
  } finally {
    options.setBusy(false)
  }
}
