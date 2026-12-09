import { batch, createSignal } from 'solid-js'
import type { StreamingSettings, ZonePolygon, ZonePoint } from '../../../../../types'
import { saveStreamingPatch } from '../../../../../api/client'
import { t } from '../../../../../lib/i18n'
import { newId } from '../../../../../lib/ids'
import {
  clampPoint,
  createLatestWinsQueue,
  dragBounds,
  isValidRing,
  moveRingVertex,
  normalizeRing,
  polygonBBox,
  resizeZone,
  roundRing,
  roundZone,
  samePolygon,
  scaleRingToBBox,
  translateRing,
  withPolygons,
  zoneFromDrag,
  zoneListsEqual,
  zonePolygonsOf,
  type ResizeHandle,
  type ZoneRect,
} from '../../../../../lib/maskingZonePolicy'
import { endZoneEdit, zoneEditFocusZoneId } from '../../../../../lib/maskEditStore'
import type { AnyEditableZone, ZoneEditKind, ZoneListPatch } from '../../../../../lib/zoneEditKind'
import type { NextState } from '../../../NextState'
import { pushToast } from '../../../ui/toast'

/**
 * The zone editor's controller: everything the Live stage's picture layer
 * and the Live view's inspector do to the zones, without either of them. A
 * plain factory, not a component — it owns signals, no DOM — so the edit
 * logic runs in a node test and the two UIs built on it stay picture code
 * and chrome code.
 *
 * One implementation serves both kinds of zone the stage can edit — privacy
 * masks and motion detection areas — through a `ZoneEditKind` (lib/
 * zoneEditKind.ts): the handful of facts that are genuinely the zone type's
 * own. Everything here that is not one of those is shared, because it is
 * the same operation.
 *
 * Since issue #36 a zone is a *main zone*: a label and a flag (and, for
 * masking, a treatment) over one or more disconnected sub-region polygons.
 * Selection therefore runs zone → polygon (and, mid-gesture, polygon →
 * vertex): `selectedId` names the main zone, `selectedPolygonId` the
 * sub-region the picture and inspector act on (the first ring by default).
 * The rectangle gestures (`beginMove`/`beginResize`, the inspector's
 * fine-tune numbers, `nudge`) act on that selected polygon — for the
 * one-rectangle zones that predate sub-regions that is exactly the zone
 * itself, so the older verbs keep their meaning. Drawing a new rectangle
 * or clicking out a polygon either starts a new main zone or, when armed
 * with a target (`armDrawing`/`addArea`), joins the target zone as another
 * sub-region. The legacy rectangle fields ride along on every zone,
 * mirrored from the first sub-region's bounds.
 *
 * Three things make editing safe next to the app's settings machinery:
 *
 * - The draft is the editor's own copy of the zone list. It is seeded once
 *   from the settings mirror and never again — every settings GET (the 30 s
 *   poll included) replaces that mirror wholesale, and a draft derived from
 *   it would blink back to the stored zones mid-edit.
 * - Every save is a targeted `saveStreamingPatch` of the kind's one list
 *   key, not the panel's whole-section debounced PUT, and the writes go
 *   through a latest-wins queue: one on the wire, the rest collapsed into
 *   the last.
 * - "Done" is the one step that also updates the mirror, through
 *   `updateStreamingDebounced` like every other streaming control — and
 *   only when the draft still differs from it.
 */

/** The slice of NextState the editor reads and drives; the app's whole state object satisfies it. */
export type ZoneEditState = Pick<NextState, 'settings' | 'playerMode' | 'setPlayerMode' | 'updateStreamingDebounced'>

/** The gesture in progress. The geometry it works from stays inside the session. */
export type ZoneEditGesture =
  | { kind: 'draw' }
  | { kind: 'move'; zoneId: string }
  | { kind: 'resize'; zoneId: string; handle: ResizeHandle }
  | { kind: 'movePolygon'; zoneId: string; polygonId: string }
  | { kind: 'vertex'; zoneId: string; polygonId: string; index: number }

/** How a new sub-region is drawn: the rectangle rubber band, or clicked-out polygon points. */
export type ZoneDrawTool = 'rect' | 'polygon'

export interface ZoneEditSessionOptions<Z extends AnyEditableZone> {
  /**
   * The zone to select when the editor opens; an id that matches no zone
   * falls back to the first one. Read from the store (`startZoneEdit`'s
   * `zoneId`) when the key is absent; a `null` here means "select the first".
   */
  focusZoneId?: string | null
  /** Sends one zone list to the device. Default: `saveStreamingPatch(kind.patch(zones))`. */
  commit?: (zones: Z[]) => Promise<void>
  /** Reports a failed commit. Default: a danger toast, the kind's `saveFailed`. */
  onError?: (error: unknown) => void
}

export interface ZoneEditSession<Z extends AnyEditableZone> {
  /** The kind of zones this session edits. */
  readonly kind: ZoneEditKind<Z>
  // ── Reactive reads ──
  /** The draft zone list, in order. It changes only through this session. */
  zones(): Z[]
  /** The selected zone's id, or null when none is selected. */
  selectedId(): string | null
  /** The selected zone, or null when none is selected. */
  selectedZone(): Z | null
  /** The selected sub-region of the selected zone, or null when none is selected. */
  selectedPolygonId(): string | null
  /** The selected sub-region polygon, or null when none is selected. */
  selectedPolygon(): ZonePolygon | null
  /** True while a drag on the bare picture draws a sub-region (armed by an empty list, or by toggleDrawing). */
  drawing(): boolean
  /** The draw tool the next armed draw uses. */
  drawTool(): ZoneDrawTool
  /** The main zone an armed draw will add its sub-region to, or null for a new main zone. */
  drawTargetZoneId(): string | null
  /** The polygon points clicked so far in a polygon draw (empty outside one). */
  polygonDraft(): ZonePoint[]
  /** The gesture in progress, or null between gestures. */
  gesture(): ZoneEditGesture | null
  /**
   * The rectangle the draw in progress spans, clipped to the picture and of
   * any size — the rubber band, from the first pixel of movement. Null
   * whenever no draw is in progress.
   */
  rubberBand(): ZoneRect | null

  // ── Gestures — every point is normalized against the picture (0..1, origin top-left) ──
  /** Starts a rubber band at `point`; `zoneId` names the main zone the rectangle joins. A no-op unless drawing is armed. */
  beginDraw(point: ZonePoint, zoneId?: string | null): void
  /** Starts moving `zoneId` (its selected sub-region); the zone is selected. A no-op for an unknown id. */
  beginMove(zoneId: string, point: ZonePoint): void
  /** Starts dragging `handle` of `zoneId`'s selected sub-region; the zone is selected. */
  beginResize(zoneId: string, handle: ResizeHandle, point: ZonePoint): void
  /** Starts moving sub-region `polygonId` of the selected zone. */
  beginMovePolygon(polygonId: string, point: ZonePoint): void
  /** Starts dragging vertex `index` of sub-region `polygonId`. */
  beginVertex(polygonId: string, index: number, point: ZonePoint): void
  /** Moves the gesture's pointer to `point`, updating the draft (or the rubber band) live. No save. */
  dragTo(point: ZonePoint): void
  /** Ends the gesture and saves — exactly once, and only if a zone actually changed. */
  endGesture(): void
  /** Drops the gesture without saving: the draft goes back to how the gesture began. */
  cancelGesture(): void

  // ── Commands — each one that changes a zone also saves it ──
  /** Selects a zone of the draft, or none (`null` / an unknown id). The selection's first sub-region comes with it. */
  select(zoneId: string | null): void
  /** Selects a sub-region of a zone (`polygonId` null clears just the sub-region selection). */
  selectPolygon(zoneId: string | null, polygonId: string | null): void
  /** Flips whether a drag on the bare picture draws a sub-region (into a new main zone). */
  toggleDrawing(): void
  /** Arms drawing with `tool` into `zoneId` (null/omitted: a new main zone). */
  armDrawing(tool?: ZoneDrawTool, zoneId?: string | null): void
  /** Arms drawing another sub-region into the selected zone (a new main zone when none is selected). */
  addArea(): void
  /** Chooses how the next armed draw draws. */
  setDrawTool(tool: ZoneDrawTool): void
  /**
   * One click of a polygon draw: appends the pinned point, or closes the
   * ring when the click lands on the first point (with ≥3 already down).
   */
  addPolygonPoint(point: ZonePoint): void
  /** Closes the polygon draw in progress if it is a valid ring; an invalid one stays open for Esc. */
  finishPolygon(): void
  /** Drops the polygon points clicked so far; the armed draw stays armed. */
  cancelPolygon(): void
  /**
   * Applies `patch` to a zone — the selected one unless `zoneId` names
   * another. Geometry (x/y/width/height) re-fits the selected sub-region's
   * bounds and lands on the four-decimal grid; a number that is not one
   * (an empty field parses to NaN) leaves that field alone. Nothing
   * happens when nothing changes.
   */
  updateZone(patch: Partial<Omit<Z, 'id'>>, zoneId?: string | null): void
  /** Re-fits one sub-region's bounds to `bbox` (the pieces given), keeping its shape. */
  updatePolygonBbox(bbox: Partial<ZoneRect>, polygonId?: string | null): void
  /** Removes a sub-region; removing a main zone's last one removes the zone. */
  removePolygon(polygonId: string): void
  /** Removes a zone. Removing the selected one moves the selection to its neighbour. */
  removeZone(zoneId: string): void
  /** Moves the selected sub-region by a fixed step, stopping at the frame's edges. */
  nudge(dx: number, dy: number): void

  // ── The master switch ──
  /** True while the device's master switch for this kind is on — the gate every zone of the kind sits behind. */
  masterEnabled(): boolean
  /** Turns that master switch on or off, through the streaming mirror like every streaming control. */
  setMasterEnabled(on: boolean): void

  // ── Lifecycle ──
  /** "Done": publishes the final list to the settings mirror if it still differs, then ends the edit. */
  finish(): void
  /** Releases the editor without publishing — the owner is going away. */
  dispose(): void
}

/** A number that can be used, or the zone's current value for one that cannot. */
function usable(value: number | undefined, fallback: number): number {
  return typeof value === 'number' && Number.isFinite(value) ? value : fallback
}

/** The draft copy of a seeded zone: its sub-regions materialized, legacy fields mirrored. */
function materialize<Z extends AnyEditableZone>(zone: Z): Z {
  return withPolygons(
    zone,
    zonePolygonsOf(zone).map((polygon) => ({
      ...polygon,
      points: polygon.points.map((p) => ({ ...p })),
    })),
  )
}

/**
 * The editor for one edit session. `state` is the app's shared state (or
 * any object with the four members it reads — see ZoneEditState); `kind`
 * says which zones (see lib/zoneEditKind.ts); the options inject the two
 * effects, for tests.
 *
 * Creating the session switches the stage's feed to MJPEG and reads the
 * settings mirror once; it does not navigate, open anything, or save.
 */
export function createZoneEditSession<Z extends AnyEditableZone>(
  state: ZoneEditState,
  kind: ZoneEditKind<Z>,
  options: ZoneEditSessionOptions<Z> = {},
): ZoneEditSession<Z> {
  const commitZones = options.commit ?? ((zones: Z[]) => saveStreamingPatch(kind.patch(zones) as ZoneListPatch))
  const reportError = options.onError ?? (() => pushToast('danger', t(kind.messages.saveFailed)))

  // ── The draft ──
  const seed = kind.seed(state.settings()?.streaming).map(materialize)
  const [zones, setZones] = createSignal<Z[]>(seed)
  const [selectedId, setSelectedId] = createSignal<string | null>(null)
  const [selectedPolygonId, setSelectedPolygonId] = createSignal<string | null>(null)
  const [drawing, setDrawing] = createSignal(seed.length === 0)
  const [drawTool, setDrawToolSignal] = createSignal<ZoneDrawTool>('rect')
  const [polygonDraft, setPolygonDraft] = createSignal<ZonePoint[]>([])
  const [gesture, setGesture] = createSignal<ZoneEditGesture | null>(null)
  const [rubberBand, setRubberBand] = createSignal<ZoneRect | null>(null)
  // Plain variables, set by the draw arming commands and read at gesture end:
  // which main zone an armed draw adds its sub-region to (null = a new zone).
  let drawTargetZoneId: string | null = null

  // The zone the entry point named, else the first. An empty list has nothing to select — and arms drawing.
  // The focus: the option when given, else the armed request's — but only
  // the request of this session's kind, so a motion request arming while a
  // masking session is built can never leak its focus across.
  const focus = 'focusZoneId' in options ? options.focusZoneId : zoneEditFocusZoneId(kind)
  const initial = seed.find((zone) => zone.id === focus) ?? seed[0]
  setSelectedId(initial?.id ?? null)
  setSelectedPolygonId(initial ? (zonePolygonsOf(initial)[0]?.id ?? null) : null)

  function findZone(zoneId: string | null | undefined): Z | undefined {
    if (zoneId === null || zoneId === undefined) return undefined
    return zones().find((zone) => zone.id === zoneId)
  }

  /** The polygon of `zone` named by `polygonId`, else its first ring. */
  function polygonOf(zone: Z, polygonId?: string | null): ZonePolygon | null {
    const rings = zonePolygonsOf(zone)
    if (rings.length === 0) return null
    return rings.find((ring) => ring.id === polygonId) ?? rings[0]
  }

  // Derived on read: a handful of zones, and it stays true through every
  // draft write without a second signal to keep in step.
  function selectedZone(): Z | null {
    return findZone(selectedId()) ?? null
  }

  function selectedPolygon(): ZonePolygon | null {
    const zone = selectedZone()
    if (!zone) return null
    const rings = zonePolygonsOf(zone)
    return rings.find((ring) => ring.id === selectedPolygonId()) ?? rings[0] ?? null
  }

  /** The id of the zone holding `polygonId`, or null when no zone does. */
  function zoneIdOfPolygon(polygonId: string): string | null {
    return zones().find((zone) => zonePolygonsOf(zone).some((ring) => ring.id === polygonId))?.id ?? null
  }

  /** Swaps one zone for a new object; the list is never mutated in place. */
  function replaceZone(zoneId: string, zone: Z): void {
    setZones((list) => {
      let changed = false
      const next = list.map((item) => {
        if (item.id !== zoneId || item === zone) return item
        changed = true
        return zone
      })
      return changed ? next : list
    })
  }

  /** [zone] with one of its rings replaced by `ring` (same id), legacy fields re-mirrored. */
  function replacePolygon(zone: Z, ring: ZonePolygon): Z {
    return withPolygons(
      zone,
      zonePolygonsOf(zone).map((item) => (item.id === ring.id ? ring : item)),
    )
  }

  // ── Saves ──
  const queue = createLatestWinsQueue<Z[]>(commitZones, reportError)

  /** Saves the draft as it is now. The queue sends one write at a time and keeps only the latest waiting one. */
  function commit(): void {
    queue.push(zones())
  }

  // ── The feed switch ──
  // Zones are drawn on the MJPEG web stream, the one transport whose
  // picture is the whole frame at its true aspect; the WHEP default is a
  // clean, centre-cropped, letterboxed picture that zones cannot be placed
  // on. The rung the user was on is remembered here and put back on exit.
  const previousMode = state.playerMode()
  state.setPlayerMode('mjpeg')
  let ended = false

  function release(): void {
    if (ended) return
    ended = true
    // MJPEG failing during the edit lets StreamPreview's ladder fall through
    // to HLS. A user who was already on MJPEG is left on whatever the ladder
    // chose: forcing MJPEG back would revive a rung that just gave up.
    if (previousMode !== 'mjpeg') state.setPlayerMode(previousMode)
  }

  // ── Gestures ──
  // Where the pointer went down, where it is now, and the zone as it was
  // when the gesture began. Plain variables: the UI reads the gesture's
  // effect in the draft and the rubber band, never this bookkeeping.
  let origin: ZonePoint = { x: 0, y: 0 }
  let pointer: ZonePoint = { x: 0, y: 0 }
  let startZone: Z | null = null
  let startPolygon: ZonePolygon | null = null

  /** Where a pointer-down lands a new gesture, or null when it cannot start one. */
  function gestureStart(point: ZonePoint): ZonePoint | null {
    if (ended || gesture() !== null) return null
    return clampPoint(point)
  }

  /** The ring a move/resize/vertex gesture has with its pointer at `at` — always from the gesture's start. */
  function gesturePoints(active: ZoneEditGesture, start: ZonePolygon, at: ZonePoint): ZonePoint[] {
    const dx = at.x - origin.x
    const dy = at.y - origin.y
    if (active.kind === 'vertex') {
      const moved = moveRingVertex(start.points, active.index, at)
      // A vertex dragged through its neighbours would fold the ring into
      // a self-intersection (which the device drops): it sticks instead.
      return isValidRing(moved) ? moved : start.points.map((pt) => ({ ...pt }))
    }
    if (active.kind === 'resize') {
      const box = polygonBBox(start.points)
      if (!box) return start.points.map((p) => ({ ...p }))
      return scaleRingToBBox(start.points, resizeZone(box, active.handle, dx, dy))
    }
    return translateRing(start.points, dx, dy)
  }

  function clearGesture(): void {
    batch(() => {
      setGesture(null)
      setRubberBand(null)
    })
  }

  /** Selects [zone] and its [polygon] (or the zone's first ring) in the same beat. */
  function selectBoth(zone: Z, polygonId?: string | null): void {
    const ring = polygonOf(zone, polygonId)
    batch(() => {
      setSelectedId(zone.id)
      setSelectedPolygonId(ring?.id ?? null)
    })
  }

  function beginDraw(point: ZonePoint, zoneId?: string | null): void {
    // A drag on the picture draws only while drawing is armed. With the
    // polygon tool armed, a press counts as one clicked point instead.
    if (!drawing()) return
    if (zoneId !== undefined) drawTargetZoneId = zoneId
    if (drawTool() === 'polygon') {
      addPolygonPoint(point)
      return
    }
    const start = gestureStart(point)
    if (!start) return
    origin = start
    pointer = start
    startZone = null
    startPolygon = null
    batch(() => {
      setGesture({ kind: 'draw' })
      setRubberBand(dragBounds(start, start))
    })
  }

  /** The snapshot bookkeeping every polygon gesture shares; false when the zone is unknown. */
  function beginPolygonGesture(
    zone: Z,
    polygonId: string | null,
    point: ZonePoint,
    active: ZoneEditGesture,
  ): boolean {
    const ring = polygonOf(zone, polygonId)
    const start = gestureStart(point)
    if (!ring || !start) return false
    origin = start
    pointer = start
    startZone = zone
    startPolygon = ring
    selectBoth(zone, ring.id)
    setGesture(active)
    return true
  }

  function beginMove(zoneId: string, point: ZonePoint): void {
    const zone = findZone(zoneId)
    if (!zone) return
    // The legacy move carries the zone's selected sub-region (its first
    // ring when the selection names none).
    beginPolygonGesture(zone, selectedPolygonId(), point, { kind: 'move', zoneId: zone.id })
  }

  function beginResize(zoneId: string, handle: ResizeHandle, point: ZonePoint): void {
    const zone = findZone(zoneId)
    if (!zone) return
    beginPolygonGesture(zone, selectedPolygonId(), point, { kind: 'resize', zoneId: zone.id, handle })
  }

  function beginMovePolygon(polygonId: string, point: ZonePoint): void {
    const zoneId = zoneIdOfPolygon(polygonId)
    const zone = findZone(zoneId)
    if (!zone) return
    beginPolygonGesture(zone, polygonId, point, { kind: 'movePolygon', zoneId: zone.id, polygonId })
  }

  function beginVertex(polygonId: string, index: number, point: ZonePoint): void {
    const zoneId = zoneIdOfPolygon(polygonId)
    const zone = findZone(zoneId)
    if (!zone) return
    beginPolygonGesture(zone, polygonId, point, { kind: 'vertex', zoneId: zone.id, polygonId, index })
  }

  function dragTo(point: ZonePoint): void {
    const active = gesture()
    if (ended || !active) return
    const at = clampPoint(point)
    // A pointer position that is not a number is not a position; the gesture waits for the next one.
    if (!at) return
    pointer = at
    if (active.kind === 'draw') {
      setRubberBand(dragBounds(origin, at))
      return
    }
    const start = startPolygon
    const zone = startZone
    if (start && zone) {
      const current = findZone(zone.id) ?? zone
      replaceZone(zone.id, replacePolygon(current, { ...start, points: roundRing(gesturePoints(active, start, at)) }))
    }
  }

  /** The new main zone (or added sub-region) a finished draw creates, selected. */
  function finishDrawnRing(ring: ZonePolygon): void {
    const target = drawTargetZoneId !== null ? findZone(drawTargetZoneId) : undefined
    if (target) {
      const next = withPolygons(target, [...zonePolygonsOf(target), ring])
      replaceZone(target.id, next)
      selectBoth(next, ring.id)
    } else {
      const box = polygonBBox(ring.points)
      if (!box) return
      const zone = kind.createZone(roundZone(box), zones(), ring.points)
      batch(() => {
        setZones((list) => [...list, zone])
        selectBoth(zone, zonePolygonsOf(zone)[0]?.id)
      })
      // createZone mints the ring from the points it was handed; select
      // that ring (it is the zone's first, and usually only, ring).
      setSelectedPolygonId(zonePolygonsOf(zone)[0]?.id ?? null)
    }
    batch(() => {
      setDrawing(false)
      setPolygonDraft([])
    })
    drawTargetZoneId = null
    commit()
  }

  function endGesture(): void {
    // No gesture in progress — or one that already ended: never a second save.
    const active = gesture()
    if (ended || !active) return
    clearGesture()
    if (active.kind === 'draw') {
      // One shot: a drag too small to be a zone (a tap, a slip of the
      // pointer) creates nothing and leaves drawing armed for the next try.
      const rect = zoneFromDrag(origin, pointer)
      if (!rect) return
      const rounded = roundZone(rect)
      const ring: ZonePolygon = {
        id: newId(),
        points: roundRing([
          { x: rounded.x, y: rounded.y },
          { x: rounded.x + rounded.width, y: rounded.y },
          { x: rounded.x + rounded.width, y: rounded.y + rounded.height },
          { x: rounded.x, y: rounded.y + rounded.height },
        ]),
      }
      finishDrawnRing(ring)
      return
    }
    const start = startPolygon
    const zone = startZone
    if (!start || !zone) return
    const points = roundRing(gesturePoints(active, start, pointer))
    // A drag that ended where it began changed nothing: the ring goes back
    // exactly as it was, and nothing is saved.
    if (samePolygon({ ...start, points }, start)) {
      replaceZone(zone.id, zone)
      return
    }
    replaceZone(zone.id, replacePolygon(findZone(zone.id) ?? zone, { ...start, points }))
    commit()
  }

  function cancelGesture(): void {
    const active = gesture()
    if (ended || !active) return
    const start = startZone
    clearGesture()
    // A move or resize in flight had been writing the draft live; put the zone back.
    if (start) replaceZone(start.id, start)
  }

  // ── Commands ──
  // No command runs while a gesture is in flight: a drag owns the draft
  // until it ends or is cancelled, so a keystroke can never pull a zone out
  // from under the pointer.

  function select(zoneId: string | null): void {
    if (ended || gesture() !== null) return
    const zone = findZone(zoneId)
    batch(() => {
      setSelectedId(zone?.id ?? null)
      setSelectedPolygonId(zone ? (zonePolygonsOf(zone)[0]?.id ?? null) : null)
    })
  }

  function selectPolygon(zoneId: string | null, polygonId: string | null): void {
    if (ended || gesture() !== null) return
    const zone = findZone(zoneId)
    if (!zone) {
      batch(() => {
        setSelectedId(null)
        setSelectedPolygonId(null)
      })
      return
    }
    const rings = zonePolygonsOf(zone)
    batch(() => {
      setSelectedId(zone.id)
      setSelectedPolygonId(
        polygonId === null ? null : (rings.find((ring) => ring.id === polygonId)?.id ?? rings[0]?.id ?? null),
      )
    })
  }

  function toggleDrawing(): void {
    if (ended || gesture() !== null) return
    const next = !drawing()
    if (next) drawTargetZoneId = null
    else {
      drawTargetZoneId = null
      setPolygonDraft([])
    }
    setDrawing(next)
  }

  function armDrawing(tool?: ZoneDrawTool, zoneId?: string | null): void {
    if (ended || gesture() !== null) return
    if (tool) setDrawToolSignal(tool)
    drawTargetZoneId = zoneId ?? null
    setPolygonDraft([])
    setDrawing(true)
  }

  function addArea(): void {
    armDrawing(drawTool(), selectedId())
  }

  function setDrawTool(tool: ZoneDrawTool): void {
    if (ended || gesture() !== null) return
    setDrawToolSignal(tool)
    setPolygonDraft([])
  }

  /** How close a click must land to the first point to close a polygon (picture fractions). */
  const POLYGON_CLOSE_SNAP = 0.025

  function addPolygonPoint(point: ZonePoint): void {
    if (ended || gesture() !== null || !drawing()) return
    const pinned = clampPoint(point)
    if (!pinned) return
    const draft = polygonDraft()
    const first = draft[0]
    if (
      first &&
      draft.length >= 3 &&
      Math.abs(pinned.x - first.x) <= POLYGON_CLOSE_SNAP &&
      Math.abs(pinned.y - first.y) <= POLYGON_CLOSE_SNAP
    ) {
      finishPolygon()
      return
    }
    setPolygonDraft([...draft, pinned])
  }

  function finishPolygon(): void {
    if (ended || gesture() !== null) return
    const draft = polygonDraft()
    const ring = normalizeRing(draft)
    if (!ring || !isValidRing(ring)) return
    finishDrawnRing({ id: newId(), points: roundRing(ring) })
  }

  function cancelPolygon(): void {
    if (ended || gesture() !== null) return
    setPolygonDraft([])
  }

  function updateZone(patch: Partial<Omit<Z, 'id'>>, zoneId: string | null | undefined = selectedId()): void {
    if (ended || gesture() !== null) return
    const zone = findZone(zoneId)
    if (!zone) return
    // The kind's own fields (label, enabled, a mask's type and blur...) go on
    // verbatim through the kind; the rectangle re-fits the selected
    // sub-region's bounds, shape preserved. Splitting by deleting off a
    // copy keeps the kinds' own types intact — no cast that would have to
    // claim more than a generic can know.
    const fields: Partial<Omit<Z, 'id'>> = { ...patch }
    const ring = polygonOf(zone, zone.id === selectedId() ? selectedPolygonId() : null)
    const box = ring ? (polygonBBox(ring.points) ?? zone) : zone
    const geometry = {
      x: usable(fields.x, box.x),
      y: usable(fields.y, box.y),
      width: usable(fields.width, box.width),
      height: usable(fields.height, box.height),
    }
    delete fields.x
    delete fields.y
    delete fields.width
    delete fields.height
    let next: Z = kind.applyFields(zone, fields)
    // Only a real change of geometry re-fits the bounds, so a label edit
    // leaves a zone the editor has not touched exactly as the device has it.
    if (
      ring &&
      (geometry.x !== box.x ||
        geometry.y !== box.y ||
        geometry.width !== box.width ||
        geometry.height !== box.height)
    ) {
      const points = roundRing(scaleRingToBBox(ring.points, roundZone(geometry)))
      next = replacePolygon(next, { ...ring, points })
    }
    // Nothing changed (the same value typed again, or a geometry that the frame rule turns back into itself): nothing to save.
    if (kind.sameZone(next, zone)) return
    replaceZone(zone.id, next)
    commit()
  }

  function updatePolygonBbox(bbox: Partial<ZoneRect>, polygonId: string | null | undefined = selectedPolygonId()): void {
    if (ended || gesture() !== null) return
    const zoneId = selectedId()
    const zone = findZone(zoneId)
    if (!zone) return
    const ring = polygonOf(zone, polygonId)
    if (!ring) return
    const box = polygonBBox(ring.points)
    if (!box) return
    const geometry = {
      x: usable(bbox.x, box.x),
      y: usable(bbox.y, box.y),
      width: usable(bbox.width, box.width),
      height: usable(bbox.height, box.height),
    }
    const points = roundRing(scaleRingToBBox(ring.points, roundZone(geometry)))
    if (samePolygon({ ...ring, points }, ring)) return
    replaceZone(zone.id, replacePolygon(zone, { ...ring, points }))
    commit()
  }

  function removePolygon(polygonId: string): void {
    if (ended || gesture() !== null) return
    const zoneId = zoneIdOfPolygon(polygonId)
    const zone = findZone(zoneId)
    if (!zone) return
    const rings = zonePolygonsOf(zone)
    if (rings.length <= 1) {
      // The last sub-region going takes its main zone with it.
      removeZone(zone.id)
      return
    }
    const rest = rings.filter((ring) => ring.id !== polygonId)
    const next = withPolygons(zone, rest)
    replaceZone(zone.id, next)
    if (selectedPolygonId() === polygonId) {
      const index = rings.findIndex((ring) => ring.id === polygonId)
      setSelectedPolygonId(rest[index]?.id ?? rest[index - 1]?.id ?? null)
    }
    commit()
  }

  function removeZone(zoneId: string): void {
    if (ended || gesture() !== null) return
    const list = zones()
    const index = list.findIndex((zone) => zone.id === zoneId)
    if (index === -1) return
    const rest = list.filter((zone) => zone.id !== zoneId)
    batch(() => {
      setZones(rest)
      // The selection moves to the neighbour that took the removed zone's place — the one before it at the end of the list.
      if (selectedId() === zoneId) {
        const neighbour = rest[index] ?? rest[index - 1] ?? null
        setSelectedId(neighbour?.id ?? null)
        setSelectedPolygonId(neighbour ? (zonePolygonsOf(neighbour)[0]?.id ?? null) : null)
      }
      // An empty list arms drawing, exactly as an empty list does when the editor opens.
      if (rest.length === 0) setDrawing(true)
    })
    commit()
  }

  function nudge(dx: number, dy: number): void {
    if (ended || gesture() !== null) return
    const zone = selectedZone()
    if (!zone) return
    const ring = selectedPolygon()
    if (!ring) return
    const points = roundRing(translateRing(ring.points, dx, dy))
    if (samePolygon({ ...ring, points }, ring)) return
    replaceZone(zone.id, replacePolygon(zone, { ...ring, points }))
    commit()
  }

  // ── The master switch ──
  // Not draft state: the device honours a zone only while its kind's master
  // switch is on (masks paint, motion detects), so the editor's inspector
  // must be able to read the switch and flip it. It reads the settings
  // mirror live — a poll that moves it is news the operator should see — and
  // writes it the way every streaming control does. Neither touches the zone
  // draft.

  function masterEnabled(): boolean {
    return kind.masterEnabled(state.settings()?.streaming)
  }

  function setMasterEnabled(on: boolean): void {
    state.updateStreamingDebounced({ [kind.masterKey]: on } as Partial<StreamingSettings>)
  }

  // ── Lifecycle ──

  function finish(): void {
    if (ended) return
    // A gesture still in flight is dropped, not saved.
    cancelGesture()
    setPolygonDraft([])
    // Every edit is already on the device (or queued to land there); what
    // "Done" adds is the mirror, which the targeted saves never touched —
    // so the rest of the UI shows the new zones now rather than at the next
    // poll. Skipped when the mirror agrees. The mirror still carries the
    // zones as seeded (with their materialized rings), so the comparison
    // runs against this session's own seed shape — a legacy zone the
    // operator never touched reads the same and saves nothing.
    const final = zones()
    const mirror = kind.seed(state.settings()?.streaming).map(materialize)
    if (!zoneListsEqual(final, mirror, kind.sameZone)) {
      state.updateStreamingDebounced(kind.patch(final.slice()) as Partial<StreamingSettings>)
    }
    release()
    endZoneEdit()
  }

  function dispose(): void {
    if (ended) return
    // The gesture in flight is dropped with the editor. Commits already
    // queued still land: the queue belongs to the edits, not to the editor.
    cancelGesture()
    release()
  }

  return {
    kind,
    zones,
    selectedId,
    selectedZone,
    selectedPolygonId,
    selectedPolygon,
    drawing,
    drawTool,
    drawTargetZoneId: () => drawTargetZoneId,
    polygonDraft,
    gesture,
    rubberBand,
    beginDraw,
    beginMove,
    beginResize,
    beginMovePolygon,
    beginVertex,
    dragTo,
    endGesture,
    cancelGesture,
    select,
    selectPolygon,
    toggleDrawing,
    armDrawing,
    addArea,
    setDrawTool,
    addPolygonPoint,
    finishPolygon,
    cancelPolygon,
    updateZone,
    updatePolygonBbox,
    removePolygon,
    removeZone,
    nudge,
    masterEnabled,
    setMasterEnabled,
    finish,
    dispose,
  }
}
