// @vitest-environment jsdom
import { describe, expect, it } from 'vitest'
import {
  CONTROL_FIELDS,
  CONTROL_ITEMS,
  FIELD_EXCLUSIONS,
  controlItem,
  customControlItems,
} from './controlItemCatalog'
import { INSPECTOR_SECTIONS } from './inspectorRegistry'

/**
 * The registry-completeness gate (the CameraFieldCatalog completeness-test
 * shape): the catalog, the inspector registry, `CONTROL_FIELDS` and the
 * exclusion list must agree exactly, so a setting added in one place
 * without its field — or without a declared panel-only exclusion — fails
 * here instead of silently never rendering in a custom section.
 */
describe('controlItemCatalog registry completeness', () => {
  const uniqueItems = [...new Map(CONTROL_ITEMS.map((item) => [item.id, item])).values()]
  const uniqueCustomIds = [...new Set(customControlItems().map((item) => item.id))].sort()

  it('every inspectorRegistry itemId resolves to a catalog definition', () => {
    for (const section of INSPECTOR_SECTIONS) {
      for (const id of section.itemIds) {
        expect(controlItem(id), `${section.id} item ${id}`).toBeDefined()
      }
    }
  })

  it('every custom catalog id has a field, and CONTROL_FIELDS holds exactly the custom ids', () => {
    expect(Object.keys(CONTROL_FIELDS).sort()).toEqual(uniqueCustomIds)
    for (const item of customControlItems()) {
      expect(item.field, `${item.id} field`).toBeDefined()
      expect(CONTROL_FIELDS[item.id]).toBe(item.field)
    }
  })

  it('every catalog id is rendered by some field or declared excluded — never both, never neither', () => {
    for (const item of uniqueItems) {
      const hasField = item.field != null
      const exclusion = FIELD_EXCLUSIONS[item.id]
      if (item.custom) {
        expect(hasField, `${item.id} custom => field`).toBe(true)
        expect(exclusion, `${item.id} custom => no exclusion`).toBeUndefined()
      } else {
        expect(hasField, `${item.id} non-custom => no field`).toBe(false)
        expect(exclusion?.trim().length, `${item.id} exclusion reason`).toBeGreaterThan(0)
      }
      // `custom` is derived from the field binding, so the two can never drift.
      expect(item.custom).toBe(item.id in CONTROL_FIELDS)
    }
  })

  it('every exclusion names a real, non-custom catalog id', () => {
    const catalogIds = new Set(uniqueItems.map((item) => item.id))
    for (const id of Object.keys(FIELD_EXCLUSIONS)) {
      expect(catalogIds.has(id), `excluded ${id} is in the catalog`).toBe(true)
      expect(controlItem(id)?.custom, `excluded ${id} is not custom`).toBe(false)
    }
  })
})
