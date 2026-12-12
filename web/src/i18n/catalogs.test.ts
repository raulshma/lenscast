// Catalog integrity: every non-en catalog's key set must be a subset of en's
// (en is the typed source of truth), no catalog may carry an empty value, and
// en itself must not declare a key twice (a duplicate object literal would
// silently shadow the earlier string). Plural families make the ru subset
// check strict on purpose: en carries all four _one/_few/_many/_other
// suffixes of each family.
import { readFileSync } from 'node:fs'
import { describe, expect, it } from 'vitest'
import { en } from './en'
import { de } from './de'
import { es } from './es'
import { fr } from './fr'
import { ru } from './ru'
import { zh } from './zh'
import { pt } from './pt'
import { SHORTCUT_ACTIONS } from '../lib/shortcuts'

const CATALOGS: Record<string, Partial<Record<string, string>>> = { de, es, fr, ru, zh, pt }

// The stream-stats UI (issue #25): the Preview menu's stats toggle, its
// shortcut entry, and the connection-quality panel with its section titles
// and row labels. A key in these namespaces must be translated in every
// locale, and its {placeholders} must match en's exactly — the subset rule
// above only guards en's direction, so without this the new key would be
// silently missing (or wrongly interpolated) in six catalogs.
const STREAM_STATS_PREFIXES = ['preview.stats', 'stats.state.', 'shortcuts.action.stats', 'cq.']

// The motion diagnostics: the Live stage's overlay (its switch, its readout,
// and why there are no cells to draw) and the Security panel's record of the
// gate's suppressed episodes. The same two guards as the stream-stats keys.
const MOTION_PREFIXES = ['motion.', 'security.diag.', 'security.suggest.']

// The recording-start refusals (issue #31): the sentences a Start answers with
// when the device did not take it — a recording was already live, the previous
// one is still being saved, or the system refused the service. The same two
// guards again; the restart/reset refusals are deliberately en-only.
const RECORDING_START_DENIED_KEYS = [
  'recording.startDenied.active',
  'recording.startDenied.finalizing',
  'recording.startDenied.blocked',
  'recording.startDenied.generic',
]

// Pending verb labels and late recording failures (closing #30-#32).
const RECORDING_SETTLE_AND_FAILURE_KEYS = [
  'recording.starting',
  'recording.stopping',
  'recording.failed.start',
  'recording.failed.recording',
  'recording.failed.dropped',
  'recording.failed.generic',
  'interval.starting',
  'interval.stopping',
]

const ILLUMINANCE_KEYS = [
  'overlay.illuminance',
  'overlay.illuminanceUnavailable',
  'overlay.illuminanceWaiting',
  'overlay.illuminanceValue',
  'automation.trigger.illuminance',
  'automation.triggerDesc.illuminance',
  'automation.summary.triggerLuxBelow',
  'automation.summary.triggerLuxAbove',
  'automation.param.luxThreshold',
  'automation.condition.illuminance',
  'automation.conditionDesc.illuminance',
  'automation.param.luxMin',
  'automation.param.luxMax',
  'automation.summary.conditionLuxBetween',
  'automation.summary.conditionLuxMin',
  'automation.summary.conditionLuxMax',
  'automation.summary.conditionLuxAny',
  'automation.illuminanceNow',
]

// The audit trail's download and its addresses (issue #41).
const ADDRESS_KEYS = ['audit.download', 'audit.downloadFailed', 'audit.fromIp', 'auth.fromIp']

function isStreamStatsKey(key: string): boolean {
  return STREAM_STATS_PREFIXES.some((prefix) => key.startsWith(prefix))
}

function isMotionKey(key: string): boolean {
  return MOTION_PREFIXES.some((prefix) => key.startsWith(prefix))
}

function isInspectorKey(key: string): boolean {
  return key === 'next.inspector' || key.startsWith('next.inspector.')
}

function placeholders(value: string): string {
  return [...value.matchAll(/\{(\w+)\}/g)].map((m) => m[1]).sort().join(',')
}

/** Key-name tokens declared in the module source, in order — duplicates show up twice. */
function sourceKeys(file: string): string[] {
  const text = readFileSync(new URL(`./${file}`, import.meta.url), 'utf8')
  return [...text.matchAll(/^\s*'([^']+)':/gm)].map((m) => m[1])
}

describe('catalog integrity', () => {
  it('en has no duplicate keys and no empty values', () => {
    const keys = sourceKeys('en.ts')
    expect(new Set(keys).size).toBe(keys.length)
    for (const [key, value] of Object.entries(en)) {
      expect(value.length, `en['${key}'] is empty`).toBeGreaterThan(0)
    }
  })

  it('every non-en key exists in en (the type union, enforced at runtime too)', () => {
    for (const [name, catalog] of Object.entries(CATALOGS)) {
      const extras = Object.keys(catalog).filter((key) => !(key in en))
      expect(extras, `${name} has keys missing from en`).toEqual([])
    }
  })

  it('no non-en catalog has empty values', () => {
    for (const [name, catalog] of Object.entries(CATALOGS)) {
      for (const [key, value] of Object.entries(catalog)) {
        expect((value ?? '').length, `${name}['${key}'] is empty`).toBeGreaterThan(0)
      }
    }
  })

  it('plural families exist with all four suffixes in en and ru, one/other elsewhere', () => {
    const families = [...new Set(Object.keys(en)
      .filter((k) => /_(one|few|many|other)$/.test(k))
      .map((k) => k.replace(/_(one|few|many|other)$/, '')))]
    expect(families.length).toBeGreaterThan(5)
    for (const base of families) {
      for (const suffix of ['one', 'few', 'many', 'other']) {
        expect(`${base}_${suffix}` in en, `en missing ${base}_${suffix}`).toBe(true)
      }
      expect(`${base}_one` in ru, `ru missing ${base}_one`).toBe(true)
      expect(`${base}_few` in ru, `ru missing ${base}_few`).toBe(true)
      expect(`${base}_many` in ru, `ru missing ${base}_many`).toBe(true)
      expect(`${base}_other` in ru, `ru missing ${base}_other`).toBe(true)
      for (const name of ['de', 'es', 'fr', 'zh', 'pt']) {
        expect(`${base}_one` in CATALOGS[name], `${name} missing ${base}_one`).toBe(true)
        expect(`${base}_other` in CATALOGS[name], `${name} missing ${base}_other`).toBe(true)
      }
    }
  })

  it('zh stays plural-invariant: every plural value equals its _other sibling', () => {
    for (const [key, value] of Object.entries(zh)) {
      if (!/_(one|few|many|other)$/.test(key)) continue
      const other = key.replace(/_(one|few|many|other)$/, '_other')
      expect(value).toBe(zh[other])
    }
  })

  it('inspector keys exist in every locale with en-identical placeholders', () => {
    const inspectorKeys = Object.keys(en).filter(isInspectorKey)
    expect(inspectorKeys.length, 'the inspector namespace matched nothing').toBeGreaterThanOrEqual(60)
    for (const [name, catalog] of Object.entries(CATALOGS)) {
      for (const key of inspectorKeys) {
        expect(key in catalog, `${name} is missing inspector key '${key}'`).toBe(true)
        expect(
          placeholders(catalog[key] ?? ''),
          `${name}['${key}'] placeholders differ from en`,
        ).toBe(placeholders(en[key]))
      }
    }
  })

  it('illuminance keys exist in every locale with en-identical placeholders', () => {
    for (const key of ILLUMINANCE_KEYS) expect(key in en, `en missing '${key}'`).toBe(true)
    for (const [name, catalog] of Object.entries(CATALOGS)) {
      for (const key of ILLUMINANCE_KEYS) {
        expect(key in catalog, `${name} is missing illuminance key '${key}'`).toBe(true)
        expect(
          placeholders(catalog[key] ?? ''),
          `${name}['${key}'] placeholders differ from en`,
        ).toBe(placeholders(en[key]))
      }
    }
  })

  it('recording-start refusal keys exist in every locale', () => {
    // No placeholders in these sentences — only presence is guarded.
    for (const key of RECORDING_START_DENIED_KEYS) expect(key in en, `en missing '${key}'`).toBe(true)
    for (const [name, catalog] of Object.entries(CATALOGS)) {
      for (const key of RECORDING_START_DENIED_KEYS) {
        expect(key in catalog, `${name} is missing recording-start refusal key '${key}'`).toBe(true)
      }
    }
  })

  it('recording pending and failure keys exist in every locale', () => {
    for (const key of RECORDING_SETTLE_AND_FAILURE_KEYS) expect(key in en, `en missing '${key}'`).toBe(true)
    for (const [name, catalog] of Object.entries(CATALOGS)) {
      for (const key of RECORDING_SETTLE_AND_FAILURE_KEYS) {
        expect(key in catalog, `${name} is missing recording settle/failure key '${key}'`).toBe(true)
      }
    }
  })

  it('stream-stats keys exist in every locale with en-identical placeholders', () => {
    const statsKeys = Object.keys(en).filter(isStreamStatsKey)
    expect(statsKeys.length, 'the stats prefix list matched nothing').toBeGreaterThanOrEqual(16)
    for (const [name, catalog] of Object.entries(CATALOGS)) {
      for (const key of statsKeys) {
        expect(key in catalog, `${name} is missing stream-stats key '${key}'`).toBe(true)
        expect(
          placeholders(catalog[key] ?? ''),
          `${name}['${key}'] placeholders differ from en`,
          ).toBe(placeholders(en[key]))
      }
    }
  })

  it('motion diagnostics keys exist in every locale with en-identical placeholders', () => {
    const motionKeys = Object.keys(en).filter(isMotionKey)
    expect(motionKeys.length, 'the motion prefix list matched nothing').toBeGreaterThanOrEqual(15)
    for (const [name, catalog] of Object.entries(CATALOGS)) {
      for (const key of motionKeys) {
        expect(key in catalog, `${name} is missing motion key '${key}'`).toBe(true)
        expect(
          placeholders(catalog[key] ?? ''),
          `${name}['${key}'] placeholders differ from en`,
        ).toBe(placeholders(en[key]))
      }
    }
  })

  it('viewer-shell keys exist in every locale with en-identical placeholders', () => {
    const viewerKeys = Object.keys(en).filter((key) => key.startsWith('viewer.'))
    expect(viewerKeys.length, 'the viewer namespace matched nothing').toBeGreaterThanOrEqual(1)
    for (const [name, catalog] of Object.entries(CATALOGS)) {
      for (const key of viewerKeys) {
        expect(key in catalog, `${name} is missing viewer-shell key '${key}'`).toBe(true)
        expect(
          placeholders(catalog[key] ?? ''),
          `${name}['${key}'] placeholders differ from en`,
        ).toBe(placeholders(en[key]))
      }
    }
  })

  it('shortcut and toggle-notice keys exist in every locale with en-identical placeholders', () => {
    const keys = Object.keys(en).filter((key) => key.startsWith('shortcuts.') || key.startsWith('preview.toggleNotice.'))
    expect(keys.length, 'the shortcuts namespace matched nothing').toBeGreaterThanOrEqual(25)
    for (const [name, catalog] of Object.entries(CATALOGS)) {
      for (const key of keys) {
        expect(key in catalog, `${name} is missing shortcut key '${key}'`).toBe(true)
        expect(
          placeholders(catalog[key] ?? ''),
          `${name}['${key}'] placeholders differ from en`,
        ).toBe(placeholders(en[key]))
      }
    }
  })

  it('every shortcut action is named in every locale — the overlay lists them all', () => {
    for (const [name, catalog] of Object.entries(CATALOGS)) {
      for (const action of SHORTCUT_ACTIONS) {
        const key = `shortcuts.action.${action}`
        expect(key in en, `en missing '${key}'`).toBe(true)
        expect(key in catalog, `${name} is missing '${key}'`).toBe(true)
      }
    }
  })

  // The audit trail's file and addresses (issue #41): the download's label
  // and refusal, and "from {ip}" beside an audit row and a session row.
  it('audit download and address keys exist in every locale with en-identical placeholders', () => {
    for (const key of ADDRESS_KEYS) expect(key in en, `en missing '${key}'`).toBe(true)
    for (const [name, catalog] of Object.entries(CATALOGS)) {
      for (const key of ADDRESS_KEYS) {
        expect(key in catalog, `${name} is missing address key '${key}'`).toBe(true)
        expect(
          placeholders(catalog[key] ?? ''),
          `${name}['${key}'] placeholders differ from en`,
        ).toBe(placeholders(en[key]))
      }
    }
  })
})
