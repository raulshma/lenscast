// Hardcoded-string guard: every user-visible dashboard string routes
// through t()/tCount() (the typed catalogs). This scan is the tripwire for
// copy that bypasses the catalog — raw JSX text and literal
// placeholder/title/aria-label/alt attributes — so a new screen cannot
// ship English-only chrome unnoticed. The allowlist is deliberately tiny
// and named: brand/format names that are identical in every locale, format
// placeholders (example URLs, date patterns, unit symbols), and nothing
// else. Test files, the catalogs themselves, and the generated wire types
// are out of scope.
import { readdirSync, readFileSync } from 'node:fs'
import { join } from 'node:path'
import { describe, expect, it } from 'vitest'

const SRC = new URL('../', import.meta.url).pathname

const JSX_TEXT_ALLOWLIST = new Set([
  'LensCast', // brand
  'FPS', // unit abbreviation, identical in every locale
  'TX', // throughput direction abbreviation, identical in every locale
  'CSV', // file format name
  'JSON', // file format name
  'WebDAV', // protocol name
  'Telegram', // service name
  'Esc', // key cap label
])

const ATTR_ALLOWLIST = new Set([
  'LensCast', // brand (alt text)
  'ms', // unit placeholder
  'yyyy-MM-dd HH:mm:ss', // datetime format pattern (example), not prose
])

function sourceFiles(dir: string): string[] {
  const out: string[] = []
  for (const entry of readdirSync(dir, { withFileTypes: true })) {
    const path = join(dir, entry.name)
    if (entry.isDirectory()) {
      if (entry.name === 'i18n' || entry.name === 'generated') continue
      out.push(...sourceFiles(path))
    } else if (/\.(ts|tsx)$/.test(entry.name) && !entry.name.includes('.test.')) {
      out.push(path)
    }
  }
  return out
}

function offenders(text: string, pattern: RegExp, group: number): string[] {
  return [...text.matchAll(pattern)].map((m) => m[group])
}

describe('no hardcoded dashboard strings', () => {
  const files = sourceFiles(SRC)

  it('has no raw JSX text outside the brand/format allowlist', () => {
    const bad: string[] = []
    for (const file of files) {
      const text = readFileSync(file, 'utf8')
      for (const found of offenders(text, />([A-Za-z][A-Za-z ]*[A-Za-z])</g, 1)) {
        const trimmed = found.trim()
        if (!JSX_TEXT_ALLOWLIST.has(trimmed)) bad.push(`${file}: >${trimmed}<`)
      }
    }
    expect(bad, bad.join('\n')).toEqual([])
  })

  it('has no literal placeholder/title/aria-label/alt attributes', () => {
    const bad: string[] = []
    for (const file of files) {
      const text = readFileSync(file, 'utf8')
      for (const found of offenders(text, /\b(?:placeholder|title|aria-label|alt)="([^"]*[A-Za-z][^"]*)"/g, 1)) {
        if (ATTR_ALLOWLIST.has(found)) continue
        if (/^https?:\/\//.test(found)) continue // example-URL placeholders
        bad.push(`${file}: "${found}"`)
      }
    }
    expect(bad, bad.join('\n')).toEqual([])
  })
})
