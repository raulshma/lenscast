// Catalog integrity: the runtime mirror of the type gate. `en` is the one
// declaration of the key set (a const object, `MessageKey = keyof typeof en`)
// and every other locale is typed `Record<MessageKey, string>`, so a missing
// translation is a typecheck error — this file keeps only what the type
// checker cannot say, so a bare `npm test` still catches a hand-edited
// catalog: every locale's key set equals en's, and every locale carries the
// same interpolation placeholders as en for each key. (The hand-listed
// must-translate groups this file used to carry are gone — completeness is
// the default now, so adding a feature no longer edits this test.)
import { readFileSync } from 'node:fs'
import { describe, expect, it } from 'vitest'
import { en } from './en'
import { de } from './de'
import { es } from './es'
import { fr } from './fr'
import { ru } from './ru'
import { zh } from './zh'
import { pt } from './pt'

// String-keyed views for the runtime key-set/placeholder walks below (the
// keys arrive as plain strings from Object.keys/entries).
const EN_TABLE: Readonly<Record<string, string>> = en
const CATALOGS: Record<string, Readonly<Record<string, string>>> = { de, es, fr, ru, zh, pt }

function placeholders(value: string): string {
  return [...value.matchAll(/\{(\w+)\}/g)].map((m) => m[1]).sort().join(',')
}

/** Key-name tokens declared in the module source, in order — duplicates show up twice. */
function sourceKeys(file: string): string[] {
  const text = readFileSync(new URL(`./${file}`, import.meta.url), 'utf8')
  return [...text.matchAll(/^\s*'([^']+)':/gm)].map((m) => m[1])
}

describe('catalog integrity', () => {
  it('en has no duplicate keys and no catalog has empty values', () => {
    const keys = sourceKeys('en.ts')
    expect(new Set(keys).size).toBe(keys.length)
    for (const [name, catalog] of Object.entries({ en: EN_TABLE, ...CATALOGS })) {
      for (const [key, value] of Object.entries(catalog)) {
        expect(value.length, `${name}['${key}'] is empty`).toBeGreaterThan(0)
      }
    }
  })

  it('every locale carries exactly en’s key set', () => {
    const enKeys = Object.keys(en).sort()
    for (const [name, catalog] of Object.entries(CATALOGS)) {
      expect(Object.keys(catalog).sort(), `${name} key set differs from en`).toEqual(enKeys)
    }
  })

  it('every locale carries en’s interpolation placeholders for every key', () => {
    for (const [name, catalog] of Object.entries(CATALOGS)) {
      for (const [key, enValue] of Object.entries(EN_TABLE)) {
        expect(
          placeholders(catalog[key] ?? ''),
          `${name}['${key}'] placeholders differ from en`,
        ).toBe(placeholders(enValue))
      }
    }
  })

  it('plural families exist with all four suffixes in en (the locales mirror en’s key set)', () => {
    const families = [...new Set(Object.keys(en)
      .filter((k) => /_(one|few|many|other)$/.test(k))
      .map((k) => k.replace(/_(one|few|many|other)$/, '')))]
    expect(families.length).toBeGreaterThan(5)
    for (const base of families) {
      for (const suffix of ['one', 'few', 'many', 'other']) {
        expect(`${base}_${suffix}` in EN_TABLE, `en missing ${base}_${suffix}`).toBe(true)
      }
    }
  })

  it('zh stays plural-invariant: every plural value equals its _other sibling', () => {
    const zhTable: Readonly<Record<string, string>> = zh
    for (const [key, value] of Object.entries(zh)) {
      if (!/_(one|few|many|other)$/.test(key)) continue
      const other = key.replace(/_(one|few|many|other)$/, '_other')
      expect(value).toBe(zhTable[other])
    }
  })
})
