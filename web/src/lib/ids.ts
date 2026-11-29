/**
 * The one mint for client-side ids — detection zones, privacy masks, rule
 * duplicates, multi-cam tiles, inspector placements. crypto.randomUUID exists
 * only in secure contexts, and the dashboard is routinely opened over plain
 * HTTP on a LAN, where a bare call throws before the entity is ever created
 * (issue #28: both Detection Add zone buttons died this way). The device
 * treats these ids as opaque strings — it mints a UUID only for a blank one —
 * so the fallback's shape is free; it only has to be non-empty and unique
 * enough within a list. The ids.test.ts source scan keeps every mention of
 * randomUUID in this one file: a new bare call is a deliberate decision, not
 * a silent regression.
 */
export function newId(): string {
  let id: string | undefined
  try {
    if (typeof globalThis.crypto?.randomUUID === 'function') id = globalThis.crypto.randomUUID()
  } catch {
    // An engine that offers the method yet refuses the call: fall through.
  }
  return id ?? `${Date.now().toString(36)}-${Math.random().toString(36).slice(2, 10)}`
}
