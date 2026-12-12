import type { AuditEntry } from '../types'

// The audit trail as a file (issue #41): everything the device keeps, in a
// form a spreadsheet opens and a script parses. Pure — the fetch and the
// download are the audit hook's (hooks/useAuditLog), the wording is none at
// all: the file says the same thing in every locale.

/** The columns, in order; the file's first row spells them. */
export const AUDIT_CSV_COLUMNS = ['timestamp', 'action', 'detail', 'outcome', 'ip'] as const

/**
 * One CSV field (RFC 4180): a value holding a comma, a quote or a line break
 * is wrapped in quotes, and a quote inside it is doubled.
 */
export function csvField(value: string): string {
  return /[",\r\n]/.test(value) ? `"${value.replace(/"/g, '""')}"` : value
}

/**
 * A spreadsheet reads a cell that starts with `=`, `+`, `-` or `@` as a
 * formula — and the trail records text other people sent (a login name, an
 * error message). A quote in front makes it text; it stays visible, which
 * is the point: the file shows that something was there.
 */
function asSpreadsheetSafeText(value: string): string {
  return /^[=+\-@\t\r]/.test(value) ? `'${value}` : value
}

/** The moment as ISO 8601 in UTC — exact, and the same string in every time zone. */
export function csvTimestamp(timestampMs: number): string {
  return new Date(timestampMs).toISOString()
}

/** The whole trail as a CSV document: a header row, then one row per entry, in the order given. */
export function auditCsv(entries: readonly AuditEntry[]): string {
  const rows = [
    AUDIT_CSV_COLUMNS.join(','),
    ...entries.map((entry) =>
      [csvTimestamp(entry.timestampMs), entry.action, entry.detail, entry.outcome, entry.remoteIp ?? '']
        .map((value) => csvField(asSpreadsheetSafeText(value)))
        .join(','),
    ),
  ]
  return rows.join('\r\n') + '\r\n'
}

/** `lenscast-audit-20261213-140509.csv` — the moment of the download, in UTC so two of them sort. */
export function auditCsvFileName(nowMs: number = Date.now()): string {
  const [date, time] = csvTimestamp(nowMs).slice(0, 19).split('T')
  return `lenscast-audit-${date.replace(/-/g, '')}-${time.replace(/:/g, '')}.csv`
}
