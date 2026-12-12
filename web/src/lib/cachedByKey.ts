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

/** One entry of a list paired with the key its `<For>` row was minted from. */
export interface KeyedRow<T> {
  key: string
  entry: T
}

/**
 * A list paired with row keys, for a `<For>` whose `keyOf` may repeat — a
 * device reporting one session prefix twice (issue #41). A `<For>` keyed on
 * the bare key maps every repeat to one row, and a `cachedByKey` lookup
 * then resolves each of them to the first entry, so the repeats all show
 * that one. The first of a kind keeps its key and each later one carries
 * its rank. Give the `<For>` the keys (`rows().map((row) => row.key)`) and
 * `cachedByKey` the rows with `(row) => row.key`. `keyOf` must not yield a
 * key holding `#` — a session prefix is hex — or a ranked key could repeat it.
 */
export function withRowKeys<T>(list: readonly T[], keyOf: (entry: T) => string): KeyedRow<T>[] {
  const seen = new Map<string, number>()
  return list.map((entry) => {
    const key = keyOf(entry)
    const rank = seen.get(key) ?? 0
    seen.set(key, rank + 1)
    return { key: rank === 0 ? key : `${key}#${rank}`, entry }
  })
}
