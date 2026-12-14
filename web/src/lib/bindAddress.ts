// The bind-address grammar's web mirror (issue #44): the persisted
// setting is "all", "loopback", or a custom IP literal — the same
// spellings `ServerBindPolicy` canonicalizes on the device. The
// dashboard validates drafts with this subset before saving (a literal
// the device can parse), and derives the selector mode from the stored
// value; the device remains the authority (its store folds garbage on
// write, its runtime fails closed).

export type BindMode = 'all' | 'loopback' | 'custom'

/** Trim + unbracket a presented address (`[::1]` → `::1`). */
export function unbracketBindValue(value: string): string {
  const trimmed = value.trim()
  return trimmed.startsWith('[') && trimmed.endsWith(']') ? trimmed.slice(1, -1).trim() : trimmed
}

/** True when [value] is an IPv4 or IPv6 literal (zone ids rejected, like the device). */
export function isCustomIpLiteral(value: string): boolean {
  const literal = unbracketBindValue(value)
  if (!literal || literal.includes('%')) return false
  if (literal.includes(':')) {
    // IPv6: hex groups and colons only, at most one `::`, groups ≤ 4 hex
    // digits — a trailing dotted quad is allowed by the device parser and
    // accepted here, but the common forms are what a user types.
    if ((literal.match(/::/g) ?? []).length > 1) return false
    const groups = literal.split(':')
    return groups.every((g) => g === '' || /^[0-9a-fA-F]{1,4}$/.test(g) || /^\d+\.\d+\.\d+\.\d+$/.test(g))
  }
  const parts = literal.split('.')
  if (parts.length !== 4) return false
  return parts.every((p) => /^\d{1,3}$/.test(p) && Number(p) <= 255)
}

/** The selector mode a stored setting value opens on. */
export function bindModeOf(value: string | undefined): BindMode {
  const literal = unbracketBindValue(value ?? '')
  const lowered = literal.toLowerCase()
  if (lowered === '' || lowered === 'all' || literal === '::' || literal === '0.0.0.0') return 'all'
  if (lowered === 'loopback') return 'loopback'
  return 'custom'
}

/**
 * The value selecting Custom saves first: the current literal (unbracketed)
 * when [current] already is one, else the IPv4 loopback placeholder the
 * user overwrites — the dashboard cannot enumerate the device's addresses.
 */
export function seedForCustomBind(current: string | undefined): string {
  return current !== undefined && isCustomIpLiteral(current) ? unbracketBindValue(current) : '127.0.0.1'
}
