import type { MaskingZone, MotionZone, StreamingSettings, ZonePoint } from '../types'
import { API_DEFAULTS } from '../api/defaults'
import { newId } from './ids'
import { t } from './i18n'
import type { MessageKey } from '../i18n/en'
import { nextZoneColor, rectPolygonOf, sameEditableZone, sameZone, type ZoneRect } from './maskingZonePolicy'

/**
 * What differs between the two zone editors the Live stage hosts — privacy
 * masks and motion detection areas — written down once. The editor machinery
 * (the session controller, the picture layer, the bar, the inspector, the
 * store) is one implementation that runs on a kind; a kind supplies the
 * handful of facts that are genuinely the zone type's own: which settings
 * key holds the list, how a freshly drawn zone starts life, which fields
 * beyond the rectangle a zone carries, the master switch that gates it,
 * which inspector items it answers to, and what the chrome calls things.
 * Everything geometric — drawing, dragging, resizing, the frame rule,
 * saving — is shared because it is the same operation.
 *
 * `id` is a literal so a session can be narrowed to its kind without a cast.
 */

export type ZoneListPatch =
  | Pick<StreamingSettings, 'maskingZones'>
  | Pick<StreamingSettings, 'motionZones'>

/** A zone type the editor can edit. */
export type AnyEditableZone = MaskingZone | MotionZone

/** The i18n keys the shared chrome — bar, layer, inspector, refusal toast — reads for one kind. */
export interface ZoneEditMessages {
  title: MessageKey
  hint: MessageKey
  drawHint: MessageKey
  waiting: MessageKey
  selectHint: MessageKey
  fineTune: MessageKey
  keyHint: MessageKey
  saveFailed: MessageKey
  streamOffHint: MessageKey
  /** An unnamed zone's name, on the picture and in the inspector's list: "Zone {n}". */
  zoneName: MessageKey
  /** The inspector's list heading: "Masking Zones ({count})" / "Detection Zones". */
  zonesTitle: MessageKey
  /** The live readout beside a changing rectangle: "{w}% × {h}%". Geometry only — shared by both kinds. */
  dims: MessageKey
  /** The bar's arm-a-draw verb. */
  addZone: MessageKey
  /** The bar's add-another-sub-region-to-the-selected-zone verb. */
  addArea: MessageKey
  /** The bar's close-the-polygon-draw-in-progress verb. */
  finishPolygon: MessageKey
  /** The draw tool choices: the rectangle rubber band, or click-by-click polygon points. */
  rectTool: MessageKey
  polygonTool: MessageKey
  /** The hint while a polygon sub-region is being clicked out point by point. */
  drawPolygonHint: MessageKey
  /** The inspector's sub-region list heading, with the area count. */
  areasTitle: MessageKey
  /** One sub-region's remove verb in the inspector's area list. */
  removeArea: MessageKey
  /** The bar's finish verb. */
  done: MessageKey
  /** The selected zone's fields, in the inspector. */
  label: MessageKey
  labelPlaceholder: MessageKey
  enabled: MessageKey
  removeZone: MessageKey
  /** The fine-tune numbers' labels, keyed as the geometry fields are. */
  x: MessageKey
  y: MessageKey
  width: MessageKey
  height: MessageKey
  /** The inspector's banner while the master switch is off, and its one action. */
  masterOff: MessageKey
  masterOffAction: MessageKey
}

export interface ZoneEditKind<Z extends AnyEditableZone> {
  /** The kind's name: `'masking'` or `'motion'`. */
  readonly id: 'masking' | 'motion'
  /** The one `StreamingSettings` key the list lives under. */
  readonly listKey: 'maskingZones' | 'motionZones'
  /** The settings key of the master switch that gates every zone of this kind. */
  readonly masterKey: 'maskingEnabled' | 'motionDetectionEnabled'
  /**
   * The inspector-section items the kind's editor answers to — what the bar
   * and the inspector register their controls under, each the id the kind's
   * own controls already carry: its entry button's, its master switch's, its
   * zone list's.
   */
  readonly itemIds: {
    readonly edit: 'masking.edit' | 'security.edit'
    readonly master: 'masking.enabled' | 'security.motion'
    readonly zones: 'masking.zones' | 'security.zones'
  }
  /** The stored list, read off the streaming settings (empty before hydration). */
  seed(streaming: StreamingSettings | undefined): Z[]
  /** The settings patch that writes `zones` as the whole list. */
  patch(zones: readonly Z[]): ZoneListPatch
  /** The master switch's value, with the default for an unhydrated mirror. */
  masterEnabled(streaming: StreamingSettings | undefined): boolean
  /**
   * A freshly drawn zone: `rect` plus whatever the kind needs to be complete.
   * `list` is the draft the zone joins, for a kind that numbers its labels.
   */
  createZone(rect: ZoneRect, list: readonly Z[], points?: readonly ZonePoint[]): Z
  /**
   * `zone` with the editable fields of `patch` applied. Geometry is already
   * on the four-decimal grid; a field absent from the patch stays as it is.
   */
  applyFields(zone: Z, patch: Partial<Omit<Z, 'id'>>): Z
  /** The kind's own "same zone": every field, numbers within tolerance. */
  sameZone(a: Z, b: Z): boolean
  readonly messages: ZoneEditMessages
}

/**
 * `zone` with the set fields of `patch` applied. A field that is present
 * but `undefined` leaves the zone's value alone — a caller that spreads an
 * optional into the patch means "nothing to change", not "erase".
 */
function withFields<Z extends AnyEditableZone>(zone: Z, patch: Partial<Omit<Z, 'id'>>): Z {
  const next = { ...zone }
  for (const key of Object.keys(patch) as Array<keyof typeof patch>) {
    const value = patch[key]
    if (value !== undefined) Object.assign(next, { [key]: value })
  }
  return next
}

// ── Masking ──────────────────────────────────────────────────────────

/** The pixelate size a freshly drawn masking zone starts with — also the masking inspector's slider fallback when no zone is selected. */
export const MASKING_DEFAULT_PIXELATE_SIZE = 16
/** The blur radius a freshly drawn masking zone starts with — also the masking inspector's slider fallback when no zone is selected. */
export const MASKING_DEFAULT_BLUR_RADIUS = 10

export const maskingZoneEditKind: ZoneEditKind<MaskingZone> = {
  id: 'masking',
  listKey: 'maskingZones',
  masterKey: 'maskingEnabled',
  itemIds: { edit: 'masking.edit', master: 'masking.enabled', zones: 'masking.zones' },
  seed: (streaming) => streaming?.maskingZones ?? [],
  patch: (zones) => ({ maskingZones: zones as MaskingZone[] }),
  masterEnabled: (streaming) => streaming?.maskingEnabled ?? API_DEFAULTS.maskingEnabled,
  // A drawn zone starts as the panel's Add Zone makes one, and as the device's
  // own default: an enabled blackout with the standard pixel size and blur
  // radius, ready for whichever type the inspector then picks. It takes a
  // colour no zone in the draft already wears, so the picture tells them apart.
  createZone: (rect, list, points) => {
    const id = newId()
    const ring = points && points.length >= 3
      ? { id: newId(), points: points.map((pt) => ({ ...pt })) }
      : { ...rectPolygonOf({ id, ...rect }), id: newId() }
    return {
      id,
      label: '',
      enabled: true,
      type: 'BLACKOUT',
      x: rect.x,
      y: rect.y,
      width: rect.width,
      height: rect.height,
      pixelateSize: MASKING_DEFAULT_PIXELATE_SIZE,
      blurRadius: MASKING_DEFAULT_BLUR_RADIUS,
      polygons: [ring],
      color: nextZoneColor(list),
    }
  },
  applyFields: withFields,
  sameZone,
  messages: {
    title: 'privacy.editor.title',
    hint: 'privacy.editor.hint',
    drawHint: 'privacy.editor.drawHint',
    waiting: 'privacy.editor.waiting',
    selectHint: 'privacy.editor.selectHint',
    fineTune: 'privacy.editor.fineTune',
    keyHint: 'privacy.editor.keyHint',
    saveFailed: 'privacy.editor.saveFailed',
    streamOffHint: 'privacy.streamOffHint',
    zoneName: 'privacy.zone',
    zonesTitle: 'privacy.zones',
    dims: 'privacy.editor.dims',
    addZone: 'privacy.addZone',
    addArea: 'privacy.editor.addArea',
    finishPolygon: 'privacy.editor.finishPolygon',
    rectTool: 'privacy.editor.rectTool',
    polygonTool: 'privacy.editor.polygonTool',
    drawPolygonHint: 'privacy.editor.drawPolygonHint',
    areasTitle: 'privacy.editor.areas',
    removeArea: 'privacy.editor.removeArea',
    done: 'privacy.editor.done',
    label: 'privacy.label',
    labelPlaceholder: 'privacy.labelPlaceholder',
    enabled: 'privacy.enabled',
    removeZone: 'privacy.removeZone',
    x: 'privacy.x',
    y: 'privacy.y',
    width: 'privacy.width',
    height: 'privacy.height',
    masterOff: 'privacy.editor.maskingOff',
    masterOffAction: 'privacy.editor.maskingOffAction',
  },
}

// ── Motion ───────────────────────────────────────────────────────────

export const motionZoneEditKind: ZoneEditKind<MotionZone> = {
  id: 'motion',
  listKey: 'motionZones',
  masterKey: 'motionDetectionEnabled',
  itemIds: { edit: 'security.edit', master: 'security.motion', zones: 'security.zones' },
  seed: (streaming) => streaming?.motionZones ?? [],
  patch: (zones) => ({ motionZones: zones as MotionZone[] }),
  masterEnabled: (streaming) => streaming?.motionDetectionEnabled ?? API_DEFAULTS.motionDetectionEnabled,
  // A drawn zone carries the panel's own default label, "Zone {n}", numbered
  // one past the list — a motion zone's label is what the event log,
  // webhooks and MQTT quote back, so an unnamed one is a useless one.
  createZone: (rect, list, points) => {
    const id = newId()
    const ring = points && points.length >= 3
      ? { id: newId(), points: points.map((pt) => ({ ...pt })) }
      : { ...rectPolygonOf({ id, ...rect }), id: newId() }
    return {
      id,
      label: t('security.zone', { n: list.length + 1 }),
      enabled: true,
      x: rect.x,
      y: rect.y,
      width: rect.width,
      height: rect.height,
      polygons: [ring],
      color: nextZoneColor(list),
    }
  },
  applyFields: withFields,
  sameZone: sameEditableZone,
  messages: {
    title: 'security.editor.title',
    hint: 'security.editor.hint',
    drawHint: 'security.editor.drawHint',
    waiting: 'security.editor.waiting',
    selectHint: 'security.editor.selectHint',
    fineTune: 'security.editor.fineTune',
    keyHint: 'security.editor.keyHint',
    saveFailed: 'security.editor.saveFailed',
    streamOffHint: 'security.streamOffHint',
    zoneName: 'security.zone',
    zonesTitle: 'security.zones',
    // Geometry and a verb: the same words for either kind of zone.
    dims: 'privacy.editor.dims',
    addZone: 'security.addZone',
    addArea: 'security.editor.addArea',
    finishPolygon: 'security.editor.finishPolygon',
    rectTool: 'security.editor.rectTool',
    polygonTool: 'security.editor.polygonTool',
    drawPolygonHint: 'security.editor.drawPolygonHint',
    areasTitle: 'security.editor.areas',
    removeArea: 'security.editor.removeArea',
    done: 'privacy.editor.done',
    label: 'security.label',
    labelPlaceholder: 'security.labelPlaceholder',
    enabled: 'security.enabled',
    removeZone: 'security.removeZone',
    x: 'security.x',
    y: 'security.y',
    width: 'security.width',
    height: 'security.height',
    masterOff: 'security.editor.motionOff',
    masterOffAction: 'security.editor.motionOffAction',
  },
}
