import { afterEach, describe, expect, it } from 'vitest'
import settingsFixture from '../../contract/settings.json'
import { API_DEFAULTS } from '../api/defaults'
import type { MaskingZone, MotionZone, StreamingSettings } from '../types'
import { setLocale, t } from './i18n'
import { en } from '../i18n/en'
/** String-keyed view of the catalog for the dynamic-key lookups below. */
const enTable: Readonly<Record<string, string>> = en
import { de } from '../i18n/de'
import { es } from '../i18n/es'
import { fr } from '../i18n/fr'
import { pt } from '../i18n/pt'
import { ru } from '../i18n/ru'
import { zh } from '../i18n/zh'
import { maskingZoneEditKind, motionZoneEditKind, type ZoneEditKind, type ZoneEditMessages } from './zoneEditKind'
import { ZONE_COLORS, zoneColor } from './maskingZonePolicy'

// The one place the two zone editors differ, read as a contract: which
// settings key holds the list, what a drawn zone starts life as, which switch
// gates the kind, which inspector items it answers to, and what the chrome
// calls things — plus the catalog keys every one of those strings lives
// under, in all seven catalogs. No render, no session: the geometry and the
// saves are the generic editor's, and are tested there (maskEditSession.test.ts,
// motionEditSession.test.ts).

function maskingZone(id: string): MaskingZone {
  const base: MaskingZone = { id, label: 'Door', enabled: true, type: 'BLACKOUT', x: 0.25, y: 0.25, width: 0.25, height: 0.25, pixelateSize: 16, blurRadius: 10 }
  return {
    ...base,
    polygons: base.polygons ?? [{ id: `${base.id}#0`, points: [ { x: base.x, y: base.y }, { x: base.x + base.width, y: base.y }, { x: base.x + base.width, y: base.y + base.height }, { x: base.x, y: base.y + base.height } ] }],
  }
}

function motionZone(id: string, overrides: Partial<MotionZone> = {}): MotionZone {
  const base: MotionZone = { id, label: `Zone ${id}`, enabled: true, x: 0.25, y: 0.25, width: 0.25, height: 0.25, ...overrides }
  return {
    ...base,
    polygons: base.polygons ?? [{ id: `${base.id}#0`, points: [ { x: base.x, y: base.y }, { x: base.x + base.width, y: base.y }, { x: base.x + base.width, y: base.y + base.height }, { x: base.x, y: base.y + base.height } ] }],
  }
}

/** A hydrated settings mirror with the given streaming overrides. */
function streaming(overrides: Partial<StreamingSettings> = {}): StreamingSettings {
  return { ...settingsFixture.streaming, ...overrides } as unknown as StreamingSettings
}

const rect = { x: 0.1, y: 0.2, width: 0.3, height: 0.4 }

afterEach(() => {
  setLocale('en')
})

describe('the masking kind', () => {
  it('is the masking list and the masking switch', () => {
    expect(maskingZoneEditKind.id).toBe('masking')
    expect(maskingZoneEditKind.listKey).toBe('maskingZones')
    expect(maskingZoneEditKind.masterKey).toBe('maskingEnabled')
  })

  it('seeds from maskingZones, and from nothing else', () => {
    const list = [maskingZone('a')]
    expect(maskingZoneEditKind.seed(streaming({ maskingZones: list }))).toEqual(list)
    expect(maskingZoneEditKind.seed(streaming({ maskingZones: list, motionZones: [motionZone('m')] }))).toEqual(list)
  })

  it('an unhydrated mirror seeds an empty list and the API default switch', () => {
    expect(maskingZoneEditKind.seed(undefined)).toEqual([])
    expect(maskingZoneEditKind.masterEnabled(undefined)).toBe(API_DEFAULTS.maskingEnabled)
    expect(API_DEFAULTS.maskingEnabled).toBe(false)
  })

  it('patch writes the whole list under its own key and no other', () => {
    const list = [maskingZone('a'), maskingZone('b')]
    expect(maskingZoneEditKind.patch(list)).toEqual({ maskingZones: list })
  })

  it('masterEnabled reads maskingEnabled, never motionDetectionEnabled', () => {
    expect(maskingZoneEditKind.masterEnabled(streaming({ maskingEnabled: true }))).toBe(true)
    expect(maskingZoneEditKind.masterEnabled(streaming({ maskingEnabled: false, motionDetectionEnabled: true }))).toBe(false)
  })
})

describe('the motion kind', () => {
  it('is the motion list and the motion switch', () => {
    expect(motionZoneEditKind.id).toBe('motion')
    expect(motionZoneEditKind.listKey).toBe('motionZones')
    expect(motionZoneEditKind.masterKey).toBe('motionDetectionEnabled')
  })

  it('seeds from motionZones, and never from the masking list', () => {
    const list = [motionZone('a')]
    expect(motionZoneEditKind.seed(streaming({ motionZones: list }))).toEqual(list)
    // Masks on the device, no detection zones: an empty draft, not the masks.
    expect(motionZoneEditKind.seed(streaming({ maskingZones: [maskingZone('m')], motionZones: [] }))).toEqual([])
  })

  it('an unhydrated mirror seeds an empty list and the API default switch', () => {
    expect(motionZoneEditKind.seed(undefined)).toEqual([])
    expect(motionZoneEditKind.masterEnabled(undefined)).toBe(API_DEFAULTS.motionDetectionEnabled)
    expect(API_DEFAULTS.motionDetectionEnabled).toBe(false)
  })

  it('patch writes the whole list under motionZones and no other', () => {
    const list = [motionZone('a'), motionZone('b')]
    expect(motionZoneEditKind.patch(list)).toEqual({ motionZones: list })
  })

  it('masterEnabled reads motionDetectionEnabled, never maskingEnabled', () => {
    expect(motionZoneEditKind.masterEnabled(streaming({ motionDetectionEnabled: true }))).toBe(true)
    expect(motionZoneEditKind.masterEnabled(streaming({ motionDetectionEnabled: false, maskingEnabled: true }))).toBe(false)
  })

  it('a drawn zone is enabled, carries its rectangle, and is named one past the list', () => {
    expect(motionZoneEditKind.createZone(rect, [])).toEqual({
      id: expect.any(String),
      label: 'Zone 1',
      enabled: true,
      ...rect,
      polygons: [
        {
          id: expect.any(String),
          points: [
            { x: rect.x, y: rect.y },
            { x: rect.x + rect.width, y: rect.y },
            { x: rect.x + rect.width, y: rect.y + rect.height },
            { x: rect.x, y: rect.y + rect.height },
          ],
        },
      ],
      color: ZONE_COLORS[0],
    })
    expect(motionZoneEditKind.createZone(rect, [motionZone('a')]).label).toBe('Zone 2')
    expect(motionZoneEditKind.createZone(rect, [motionZone('a'), motionZone('b'), motionZone('c')]).label).toBe('Zone 4')
  })

  it('carries nothing a motion zone does not have: no mask type, no mask parameters', () => {
    expect(Object.keys(motionZoneEditKind.createZone(rect, [])).sort()).toEqual([
      'color',
      'enabled',
      'height',
      'id',
      'label',
      'polygons',
      'width',
      'x',
      'y',
    ])
  })

  it('a drawn zone takes a colour no zone in the draft already wears', () => {
    const first = motionZoneEditKind.createZone(rect, [])
    const second = motionZoneEditKind.createZone(rect, [first])
    expect(second.color).not.toBe(first.color)
    // Deleting the first never recolours the second: the colour is its own.
    expect(zoneColor(second, 0)).toBe(second.color)
  })

  it('names a drawn zone exactly as the Security panel names an added one', () => {
    // The panel's Add zone goes through createZone (SecurityPanel.test.tsx
    // pins that), so this holds by construction; pinned so it stays that way.
    const list = [motionZone('a'), motionZone('b')]
    expect(motionZoneEditKind.createZone(rect, list).label).toBe(t('security.zone', { n: 3 }))
    expect(t('security.zone', { n: 3 })).toBe('Zone 3')
  })

  it("the drawn zone's name follows the locale it is drawn in", () => {
    setLocale('de')
    expect(motionZoneEditKind.createZone(rect, []).label).toBe('Bereich 1')
    setLocale('ru')
    expect(motionZoneEditKind.createZone(rect, [motionZone('a')]).label).toBe('Зона 2')
  })

  it('two zones drawn in a row never share an id', () => {
    const first = motionZoneEditKind.createZone(rect, [])
    const second = motionZoneEditKind.createZone(rect, [first])
    expect(first.id).not.toBe(second.id)
  })

  it('applyFields applies what is set and leaves what is not', () => {
    const zone = motionZone('a')
    expect(motionZoneEditKind.applyFields(zone, { label: 'Doorway' })).toEqual({ ...zone, label: 'Doorway' })
    expect(motionZoneEditKind.applyFields(zone, { enabled: false })).toEqual({ ...zone, enabled: false })
    expect(motionZoneEditKind.applyFields(zone, { x: 0.5 })).toEqual({ ...zone, x: 0.5 })
    // A field present but undefined means "nothing to change", never "erase".
    expect(motionZoneEditKind.applyFields(zone, { label: undefined, enabled: undefined })).toEqual(zone)
    expect(motionZoneEditKind.applyFields(zone, {})).toEqual(zone)
  })

  it('applyFields leaves the id alone', () => {
    const zone = motionZone('a')
    expect(motionZoneEditKind.applyFields(zone, {}).id).toBe('a')
  })

  it('sameZone is every field: the label, the flag and the rectangle', () => {
    expect(motionZoneEditKind.sameZone(motionZone('a'), motionZone('a'))).toBe(true)
    expect(motionZoneEditKind.sameZone(motionZone('a'), motionZone('a', { label: 'Door' }))).toBe(false)
    expect(motionZoneEditKind.sameZone(motionZone('a'), motionZone('a', { enabled: false }))).toBe(false)
    expect(motionZoneEditKind.sameZone(motionZone('a'), motionZone('a', { x: 0.3 }))).toBe(false)
    expect(motionZoneEditKind.sameZone(motionZone('a'), motionZone('b'))).toBe(false)
  })
})

describe('the two kinds side by side', () => {
  it('share no setting: the lists and the switches are different keys', () => {
    expect(maskingZoneEditKind.listKey).not.toBe(motionZoneEditKind.listKey)
    expect(maskingZoneEditKind.masterKey).not.toBe(motionZoneEditKind.masterKey)
    expect(maskingZoneEditKind.id).not.toBe(motionZoneEditKind.id)
  })

  it('each names its own editor in its title, its refusal and its save failure', () => {
    const a = maskingZoneEditKind.messages
    const b = motionZoneEditKind.messages
    expect(new Set([a.title, b.title]).size).toBe(2)
    expect(new Set([a.streamOffHint, b.streamOffHint]).size).toBe(2)
    expect(new Set([a.saveFailed, b.saveFailed]).size).toBe(2)
  })

  it('differ wherever a message names the zone type: only the readout and the finish verb are shared', () => {
    const masking = maskingZoneEditKind.messages as Record<keyof ZoneEditMessages, string>
    const motion = motionZoneEditKind.messages as Record<keyof ZoneEditMessages, string>
    // The same fields in the same order: a message one kind speaks, the other speaks too.
    expect(Object.keys(motion)).toEqual(Object.keys(masking))
    const shared = (Object.keys(motion) as Array<keyof ZoneEditMessages>).filter((field) => motion[field] === masking[field])
    expect(shared).toEqual(['dims', 'done'])
  })

  it('answer to their own inspector items: the entry control, the master switch and the zone list', () => {
    expect(maskingZoneEditKind.itemIds).toEqual({ edit: 'masking.edit', master: 'masking.enabled', zones: 'masking.zones' })
    expect(motionZoneEditKind.itemIds).toEqual({ edit: 'security.edit', master: 'security.motion', zones: 'security.zones' })
    // No item is shared, so a host that hides one kind's control never hides the other kind's.
    for (const item of ['edit', 'master', 'zones'] as const) {
      expect(motionZoneEditKind.itemIds[item]).not.toBe(maskingZoneEditKind.itemIds[item])
    }
  })

  it('the English messages never call a detection zone a mask, nor a mask a detection zone', () => {
    const words = (kind: ZoneEditKind<MaskingZone | MotionZone>): string =>
      Object.values(kind.messages)
        .map((key) => enTable[key])
        .join(' ')
    expect(words(motionZoneEditKind).toLowerCase()).not.toMatch(/mask/)
    expect(words(maskingZoneEditKind).toLowerCase()).not.toMatch(/detection zone/)
  })
})

// ── The catalogs ─────────────────────────────────────────────────────

const catalogs = { en, de, es, fr, pt, ru, zh }

/**
 * The strings the Security panel's own controls read, beyond what the kind's
 * messages name: the two ways into the editor — "Edit zones", and the key
 * on each zone row (which names its zone before what it does).
 */
const MOTION_PANEL_KEYS = [
  'security.editZones',
  'security.editZoneTitle',
] as const

/** A catalog's string for `key`, or '' when the catalog lacks it (what `t` would fall back on en for). */
const lookup = (catalog: Partial<Record<string, string>>, key: string): string => catalog[key] ?? ''

describe('the editor catalog keys', () => {
  const kinds: Array<[string, ZoneEditKind<MaskingZone | MotionZone>]> = [
    ['masking', maskingZoneEditKind],
    ['motion', motionZoneEditKind],
  ]

  it('every message of every kind is translated in every catalog', () => {
    for (const [name, kind] of kinds) {
      for (const [field, key] of Object.entries(kind.messages)) {
        for (const [locale, catalog] of Object.entries(catalogs)) {
          const text = lookup(catalog, key)
          expect(text, `${locale} has no ${key} (${name}.${field})`).not.toBe('')
          // A placeholder that only repeats its own key is not a translation.
          expect(text, `${locale} ${key}`).not.toBe(key)
        }
      }
    }
  })

  it("the Security panel's own keys are translated in every catalog", () => {
    for (const key of MOTION_PANEL_KEYS) {
      for (const [locale, catalog] of Object.entries(catalogs)) {
        expect(lookup(catalog, key), `${locale} has no ${key}`).not.toBe('')
      }
    }
  })

  it('the placeholders a message is interpolated with survive every translation', () => {
    for (const [locale, catalog] of Object.entries(catalogs)) {
      // The name a drawn zone is saved under — "{n}" is the number the kind supplies.
      expect(lookup(catalog, motionZoneEditKind.messages.zoneName), locale).toContain('{n}')
      expect(lookup(catalog, maskingZoneEditKind.messages.zoneName), locale).toContain('{n}')
      const dims = lookup(catalog, motionZoneEditKind.messages.dims)
      expect(dims, locale).toContain('{w}')
      expect(dims, locale).toContain('{h}')
      // The masking list's heading counts its zones; the detection list's does not.
      expect(lookup(catalog, maskingZoneEditKind.messages.zonesTitle), locale).toContain('{count}')
      expect(lookup(catalog, motionZoneEditKind.messages.zonesTitle), locale).not.toContain('{count}')
    }
  })

  it('the refusal and the save failure name the zones the way the Security panel does', () => {
    // Not the title: an inflected language governs it — the Russian title
    // reads "зон детекции" (genitive) against the panel's "Зоны детекции".
    for (const [locale, catalog] of Object.entries(catalogs)) {
      const zones = lookup(catalog, 'security.zones').toLowerCase()
      expect(zones, locale).not.toBe('')
      const messages = motionZoneEditKind.messages
      for (const field of ['streamOffHint', 'saveFailed'] as const) {
        expect(lookup(catalog, messages[field]).toLowerCase(), `${locale} ${field}`).toContain(zones)
      }
    }
  })

  it('the off-banner names the switch the Security panel asks the operator to flip', () => {
    for (const [locale, catalog] of Object.entries(catalogs)) {
      const motion = lookup(catalog, 'security.motion').toLowerCase()
      expect(motion, locale).not.toBe('')
      expect(lookup(catalog, 'security.editor.motionOff').toLowerCase(), locale).toContain(motion)
    }
  })

  it('pins the English motion-editor wording', () => {
    expect(en['security.editor.title']).toBe('Edit detection zones')
    expect(en['security.editZones']).toBe('Edit zones')
    expect(en['security.streamOffHint']).toBe('Start the web stream to draw detection zones on the live picture.')
    expect(en['security.editor.motionOff']).toBe('Motion detection is off — these zones will not watch for motion.')
    expect(en['security.editor.motionOffAction']).toBe('Turn on motion detection')
    // The inspector's own words are the Security panel's, field for field.
    expect(motionZoneEditKind.messages).toMatchObject({
      zonesTitle: 'security.zones',
      label: 'security.label',
      labelPlaceholder: 'security.labelPlaceholder',
      enabled: 'security.enabled',
      removeZone: 'security.removeZone',
      x: 'security.x',
      y: 'security.y',
      width: 'security.width',
      height: 'security.height',
    })
  })
})
