import { describe, expect, it } from 'vitest'
import { AUDIT_CSV_COLUMNS, auditCsv, auditCsvFileName, csvField, csvTimestamp } from './auditCsv'
import type { AuditEntry } from '../types'

// The audit trail as a file (issue #41): the document is pure text, so it is
// pinned as pure text — a parser must get back exactly what went in, whoever
// wrote it and whatever they sent.

const entry = (extra: Partial<AuditEntry> = {}): AuditEntry => ({
  timestampMs: Date.UTC(2026, 11, 13, 14, 5, 9),
  action: 'PUT /api/settings',
  detail: '',
  outcome: 'ok',
  ...extra,
})

/** The reading half of RFC 4180, so the writing half is checked against a parser and not against itself. */
function parseCsv(document: string): string[][] {
  const rows: string[][] = []
  let row: string[] = []
  let field = ''
  let quoted = false
  for (let i = 0; i < document.length; i++) {
    const char = document[i]
    if (quoted) {
      if (char === '"' && document[i + 1] === '"') {
        field += '"'
        i++
      } else if (char === '"') {
        quoted = false
      } else {
        field += char
      }
    } else if (char === '"') {
      quoted = true
    } else if (char === ',') {
      row.push(field)
      field = ''
    } else if (char === '\r' && document[i + 1] === '\n') {
      row.push(field)
      rows.push(row)
      row = []
      field = ''
      i++
    } else {
      field += char
    }
  }
  return rows
}

describe('csvField', () => {
  it('a plain value is written as it is', () => {
    expect(csvField('PUT /api/settings')).toBe('PUT /api/settings')
    expect(csvField('')).toBe('')
  })

  it('a comma, a quote or a line break wraps the value in quotes', () => {
    expect(csvField('a,b')).toBe('"a,b"')
    expect(csvField('a"b')).toBe('"a""b"')
    expect(csvField('a\nb')).toBe('"a\nb"')
  })
})

describe('auditCsv', () => {
  it('opens with the column names, then one row per entry, in the order given', () => {
    const document = auditCsv([entry({ action: 'POST /api/recordings/start' }), entry()])
    const rows = parseCsv(document)
    expect(rows[0]).toEqual([...AUDIT_CSV_COLUMNS])
    expect(rows).toHaveLength(3)
    expect(rows[1][1]).toBe('POST /api/recordings/start')
    expect(rows[2][1]).toBe('PUT /api/settings')
  })

  it('an empty trail is the header alone', () => {
    expect(parseCsv(auditCsv([]))).toEqual([[...AUDIT_CSV_COLUMNS]])
  })

  it('the moment is ISO 8601 in UTC, to the millisecond', () => {
    expect(csvTimestamp(Date.UTC(2026, 11, 13, 14, 5, 9))).toBe('2026-12-13T14:05:09.000Z')
    const [first] = parseCsv(auditCsv([entry()]))[1]
    expect(first).toBe('2026-12-13T14:05:09.000Z')
  })

  it('an entry with no address has an empty cell, not the word undefined', () => {
    const [, , , , ip] = parseCsv(auditCsv([entry()]))[1]
    expect(ip).toBe('')
  })

  it('the address is its own column', () => {
    const [, , , , ip] = parseCsv(auditCsv([entry({ remoteIp: '192.0.2.10' })]))[1]
    expect(ip).toBe('192.0.2.10')
  })

  it('what other people sent survives the round trip: commas, quotes and line breaks', () => {
    const detail = 'login as "admin, guest"\nfrom 192.0.2.10, port 51234'
    const [, action, roundTripped] = parseCsv(auditCsv([entry({ action: 'login.failed', detail, outcome: 'error' })]))[1]
    expect(action).toBe('login.failed')
    expect(roundTripped).toBe(detail)
  })

  it('a cell that would open as a formula is made text', () => {
    const document = auditCsv([
      entry({ action: '=1+1', outcome: 'ok' }),
      entry({ action: '+cmd', outcome: 'ok' }),
      entry({ action: '-2+3', outcome: 'ok' }),
      entry({ action: '@SUM(A1)', outcome: 'ok' }),
      entry({ action: 'login.failed', detail: '\t=HYPERLINK("http://192.0.2.10")', outcome: 'error' }),
    ])
    const rows = parseCsv(document)
    expect(rows[1][1]).toBe("'=1+1")
    expect(rows[2][1]).toBe("'+cmd")
    expect(rows[3][1]).toBe("'-2+3")
    expect(rows[4][1]).toBe("'@SUM(A1)")
    expect(rows[5][2]).toBe("'\t=HYPERLINK(\"http://192.0.2.10\")")
  })

  it('a dash in the middle of a value is only a dash', () => {
    const [, action] = parseCsv(auditCsv([entry({ action: 'DELETE /api/media/abc-123' })]))[1]
    expect(action).toBe('DELETE /api/media/abc-123')
  })

  it('lines end CRLF, as RFC 4180 says, and the file ends with one', () => {
    const document = auditCsv([entry()])
    expect(document.endsWith('\r\n')).toBe(true)
    expect(document.replace(/\r\n/g, '')).not.toMatch(/[\r\n]/)
  })
})

describe('auditCsvFileName', () => {
  it('names the moment of the download', () => {
    expect(auditCsvFileName(Date.UTC(2026, 11, 13, 14, 5, 9))).toBe('lenscast-audit-20261213-140509.csv')
  })
})
