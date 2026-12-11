import type { Accessor } from 'solid-js'

/**
 * The per-row accessor behind a `<For>` row whose key was minted from a
 * changing list: the `For` key snapshot and the list can disagree for one
 * update pass (a removal transition, a filter that swaps the list under a
 * still-mounted row), and a plain `list().find(...)` then misses, so the
 * row's next dereference throws. Each row therefore caches the last entry
 * it saw for its own key and falls back to that cache on a miss.
 *
 * Call once per row, inside the `<For>` children function: the returned
 * getter closes over that row's key and its own cache, and reads `list()`
 * inside the getter, so a memo or effect reading the row still tracks the
 * list signal. Keys compare with `===` on `keyOf(entry)`, exactly as the
 * per-site finds did. The getter returns `undefined` only until the key
 * has been seen once (an initial miss); every pre-helper site resolved
 * that case at runtime the same way (its asserted `found ?? cached`
 * yielded `undefined`), and callers whose contract already assumes the
 * row is present — the keys came from the same list — assert that once
 * where they create the accessor.
 */
export function cachedByKey<T, K>(
  list: Accessor<readonly T[]>,
  keyOf: (entry: T) => K,
  key: K,
): Accessor<T | undefined> {
  let cached: T | undefined
  return () => {
    const found = list().find((entry) => keyOf(entry) === key)
    if (found) cached = found
    return found ?? cached
  }
}
