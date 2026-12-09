/**
 * Masking-zone geometry for the visual editor — pure math: no Solid, no DOM.
 * The picture layer maps its pixels to normalized points, and everything
 * here runs on those, so the editor's rules vitest without a render.
 *
 * The geometry is every editable zone's — a motion detection area is drawn,
 * dragged and resized by these same rules — and keeps the masking editor's
 * name, where it was written first.
 *
 * A zone's rectangle is normalized against the web-stream frame: `x` and `y`
 * are the top-left origin, `width` and `height` the size, each in 0..1 — the
 * unit is the PICTURE, never the letterboxed container around it.
 *
 * The frame rule is the editor's own. The device clamps each field on its own
 * (x, y to 0..1; width, height to 0.01..1) and silently clips the overhang,
 * so a rectangle wider than the room it has is legal on the wire. Every
 * rectangle these functions return sits inside the frame: x, y >= 0,
 * x + width and y + height <= 1, and both edges >= ZONE_MIN_SIZE.
 */
import type { MaskingZone, ZonePolygon } from '../types'

export type { ZonePolygon }

// ── Shapes ───────────────────────────────────────────────────────────

/** A point on the picture, normalized: (0, 0) is the top-left corner, (1, 1) the bottom-right. */
export interface ZonePoint {
  x: number
  y: number
}

/** A zone's rectangle on the picture, normalized, origin top-left. */
export interface ZoneRect {
  x: number
  y: number
  width: number
  height: number
}

/** A box's size in CSS pixels. */
export interface PixelSize {
  width: number
  height: number
}

/** A rectangle in CSS pixels, offset from its container's top-left corner. */
export interface PixelRect extends PixelSize {
  x: number
  y: number
}

/** The resize handles of the selected zone: the four edges and four corners. */
export type ResizeHandle = 'n' | 's' | 'e' | 'w' | 'ne' | 'nw' | 'se' | 'sw'

/** All eight handles, clockwise from the top edge. */
export const RESIZE_HANDLES: readonly ResizeHandle[] = ['n', 'ne', 'e', 'se', 's', 'sw', 'w', 'nw']

// ── Bounds ───────────────────────────────────────────────────────────

/** The smallest zone edge, as a fraction of the picture — the device's own floor (1%). */
export const ZONE_MIN_SIZE = 0.01

/** A draw drag shorter than this in either dimension is a tap, not a zone. */
export const MIN_DRAW_DRAG = 0.02

/**
 * What counts as "the same number" when a zone is compared with its
 * read-back. The device keeps the rectangle as 32-bit floats, so a stored
 * 0.3 comes back as 0.30000001192092896 — five orders below anything a
 * gesture can resolve, and inside this tolerance.
 */
export const ZONE_NUMBER_TOLERANCE = 1e-4

// Float error guard: 0.7 − 0.68 is 0.01999999999999995, which is a 2% drag
// in every sense except `>= 0.02`.
const FLOAT_EPSILON = 1e-9

function clamp(value: number, min: number, max: number): number {
  return value < min ? min : value > max ? max : value
}

/** A usable number, or `fallback` for NaN / Infinity (a zero-size picture divides to those). */
function finite(value: number, fallback: number): number {
  return Number.isFinite(value) ? value : fallback
}

/** A non-positive or non-finite extent is "no size at all". */
function extent(value: number): number {
  return Number.isFinite(value) && value > 0 ? value : 0
}

/** A coordinate moved to `next`, stopping at the frame's near and far edges. */
function slide(next: number, max: number): number {
  return next < 0 ? 0 : next > max ? max : next
}

function round4(value: number): number {
  return Math.round(value * 10_000) / 10_000
}

function near(a: number, b: number): boolean {
  return Math.abs(a - b) <= ZONE_NUMBER_TOLERANCE
}

// ── Picture fit ──────────────────────────────────────────────────────

/**
 * The `object-fit: contain` rectangle of a media box inside a container
 * box, in CSS px and offset from the container's top-left corner — the
 * picture's own box, which is what zones map onto. The preview's <img>
 * fills its container and letterboxes inside itself, so the container box
 * is the wrong target whenever the two aspect ratios differ: a 16:9 picture
 * in a 4:3 container leaves bars above and below (landscape), a portrait
 * picture in a landscape container leaves them left and right (pillarbox).
 *
 * A container with no size (unmounted, collapsed) yields a 0 × 0 rect at
 * the origin. Unknown media size — 0 × 0, what an <img>/<video> reports
 * before its first frame — yields the whole container box: there is no
 * aspect ratio to honor yet.
 */
export function containRect(container: PixelSize, media: PixelSize): PixelRect {
  const containerWidth = extent(container.width)
  const containerHeight = extent(container.height)
  const mediaWidth = extent(media.width)
  const mediaHeight = extent(media.height)
  if (containerWidth === 0 || containerHeight === 0) return { x: 0, y: 0, width: 0, height: 0 }
  if (mediaWidth === 0 || mediaHeight === 0) {
    return { x: 0, y: 0, width: containerWidth, height: containerHeight }
  }
  // The smaller of the two scales is the one that fits both ways. The axis
  // it belongs to is filled exactly rather than "up to a float ulp", and
  // the spare axis is split evenly (and never exceeds the container when
  // the ratios match).
  const byWidth = containerWidth / mediaWidth
  const byHeight = containerHeight / mediaHeight
  const [width, height] = byWidth <= byHeight
    ? [containerWidth, Math.min(mediaHeight * byWidth, containerHeight)]
    : [Math.min(mediaWidth * byHeight, containerWidth), containerHeight]
  return { x: (containerWidth - width) / 2, y: (containerHeight - height) / 2, width, height }
}

// ── Points and draws ─────────────────────────────────────────────────

/**
 * A pointer position pinned inside the picture, or null when it carries no
 * usable number. A pointer may leave the picture mid-gesture (pointer
 * capture outlives the element); the gesture simply runs on to the edge.
 */
export function clampPoint(point: ZonePoint): ZonePoint | null {
  if (!Number.isFinite(point.x) || !Number.isFinite(point.y)) return null
  return { x: clamp(point.x, 0, 1), y: clamp(point.y, 0, 1) }
}

/**
 * The rectangle a drag between two already-pinned points spans, whichever
 * way it went: right-to-left and bottom-up drags give the same rectangle as
 * their mirrored twins. No size rule — this is the rubber band, shown from
 * the first pixel of movement.
 */
export function dragBounds(from: ZonePoint, to: ZonePoint): ZoneRect {
  return {
    x: Math.min(from.x, to.x),
    y: Math.min(from.y, to.y),
    width: Math.abs(to.x - from.x),
    height: Math.abs(to.y - from.y),
  }
}

/**
 * The zone a rubber-band drag between two normalized points draws, or null
 * when the drag is smaller than 2% in either dimension (a tap, or a slip of
 * the pointer). Both ends are pinned inside the picture first, so a drag
 * that starts or ends off the picture is clipped to it.
 */
export function zoneFromDrag(from: ZonePoint, to: ZonePoint): ZoneRect | null {
  const start = clampPoint(from)
  const end = clampPoint(to)
  if (!start || !end) return null
  const zone = dragBounds(start, end)
  if (zone.width < MIN_DRAW_DRAG - FLOAT_EPSILON || zone.height < MIN_DRAW_DRAG - FLOAT_EPSILON) {
    return null
  }
  return zone
}

// ── The frame rule ───────────────────────────────────────────────────

/**
 * A rectangle brought inside the frame: size to [ZONE_MIN_SIZE, 1], then
 * origin to 0..1. A far edge that overhangs means the rectangle is wider
 * than the room its origin has, so the overhang is cut off — exactly the
 * part the device clips, which keeps the zone where it is seen instead of
 * sliding it back. Whatever is left with less than the minimum slides back
 * until it fits. A NaN or Infinity field lands on a safe value, so the
 * result is always a valid rectangle whatever comes in. A rectangle already
 * inside the frame comes back unchanged.
 *
 * This matters because the panel's percent sliders position a zone with no
 * such rule: x = 90%, width = 30% is a legal stored zone, overhanging by 20%.
 */
export function clampZone(zone: ZoneRect): ZoneRect {
  let width = clamp(finite(zone.width, ZONE_MIN_SIZE), ZONE_MIN_SIZE, 1)
  let height = clamp(finite(zone.height, ZONE_MIN_SIZE), ZONE_MIN_SIZE, 1)
  let x = clamp(finite(zone.x, 0), 0, 1)
  let y = clamp(finite(zone.y, 0), 0, 1)
  if (x + width > 1) width = Math.max(ZONE_MIN_SIZE, 1 - x)
  if (y + height > 1) height = Math.max(ZONE_MIN_SIZE, 1 - y)
  if (x + width > 1) x = 1 - width
  if (y + height > 1) y = 1 - height
  return { x, y, width, height }
}

/**
 * A zone moved by (dx, dy), in picture units. The size never changes; at
 * the frame's edges the zone stops instead of leaving the picture.
 */
export function moveZone(start: ZoneRect, dx: number, dy: number): ZoneRect {
  const zone = clampZone(start)
  return {
    x: slide(zone.x + finite(dx, 0), 1 - zone.width),
    y: slide(zone.y + finite(dy, 0), 1 - zone.height),
    width: zone.width,
    height: zone.height,
  }
}

/**
 * A zone with one edge or corner dragged by (dx, dy), in picture units. The
 * opposite edge or corner stays put, the dragged one stops at the frame and
 * ZONE_MIN_SIZE short of it — an edge can be dragged up to its partner but
 * never past it, so the zone never flips and never shrinks below 1%.
 *
 * `start` is the zone as it was when the gesture began and (dx, dy) the
 * pointer's total travel since then. Every frame of the drag recomputes
 * from that pair, never from the previous frame's result: a cumulative
 * resize drifts and sticks at the clamps, an absolute one tracks the
 * pointer exactly and comes back to the start zone when the pointer does.
 */
export function resizeZone(start: ZoneRect, handle: ResizeHandle, dx: number, dy: number): ZoneRect {
  const zone = clampZone(start)
  const moveX = finite(dx, 0)
  const moveY = finite(dy, 0)
  let left = zone.x
  let top = zone.y
  let right = zone.x + zone.width
  let bottom = zone.y + zone.height
  // The far edges go first: each near edge is bounded by its far partner.
  if (handle.includes('e')) right = clamp(right + moveX, left + ZONE_MIN_SIZE, 1)
  if (handle.includes('s')) bottom = clamp(bottom + moveY, top + ZONE_MIN_SIZE, 1)
  if (handle.includes('w')) left = clamp(left + moveX, 0, right - ZONE_MIN_SIZE)
  if (handle.includes('n')) top = clamp(top + moveY, 0, bottom - ZONE_MIN_SIZE)
  // Clamp last so the subtraction above can never leave the minimum a float ulp short.
  return clampZone({ x: left, y: top, width: right - left, height: bottom - top })
}

/**
 * The keyboard twin of `moveZone`: the same frame rule for a fixed step
 * (the arrow keys' 1%, 10% with Shift). It is the same operation, spelled
 * for the caller that moves a zone a known distance rather than a pointer's.
 */
export function nudgeZone(zone: ZoneRect, dx: number, dy: number): ZoneRect {
  return moveZone(zone, dx, dy)
}

/**
 * A rectangle on the four-decimal grid — finer than a gesture can resolve
 * (0.01% of a 4K frame's width is 0.38 px) and short on the wire. Rounding
 * can carry a far edge one step over the frame; when it does, the
 * width/height lose that step rather than the zone growing past the picture.
 */
export function roundZone(zone: ZoneRect): ZoneRect {
  const inside = clampZone(zone)
  const x = round4(inside.x)
  const y = round4(inside.y)
  return {
    x,
    y,
    width: round4(Math.min(inside.width, 1 - x)),
    height: round4(Math.min(inside.height, 1 - y)),
  }
}

// ── Equality ─────────────────────────────────────────────────────────

/**
 * Every rectangle the visual editor can edit: an identity, the two flags
 * every zone kind carries, the four normalized fields, and the editor's
 * paint. MaskingZone and MotionZone both extend it.
 */
export interface EditableZone extends ZoneRect {
  id: string
  label: string
  enabled: boolean
  /** The editor's paint; blank on zones saved before colours were stored. */
  color?: string
}

/**
 * Two zone lists as the same content: same length, same order, each pair
 * equal under `same` — the kind's own comparison, so a masking list and a
 * motion list each compare the fields that actually exist on them.
 */
export function zoneListsEqual<Z extends EditableZone>(
  a: readonly Z[],
  b: readonly Z[],
  same: (a: Z, b: Z) => boolean,
): boolean {
  if (a.length !== b.length) return false
  return a.every((zone, index) => same(zone, b[index]))
}

/** Two zones of any kind with the same id, label and enabled flag, and a rectangle that reads back the same. */
export function sameEditableZone(a: EditableZone, b: EditableZone): boolean {
  if (a.id !== b.id || a.label !== b.label || a.enabled !== b.enabled || !sameRect(a, b)) return false
  const pa = zonePolygonsOf(a)
  const pb = zonePolygonsOf(b)
  return pa.length === pb.length && pa.every((polygon, i) => samePolygon(polygon, pb[i]))
}

/**
 * Two zone lists as the same content: same length, same order, each pair
 * equal field for field. Numbers compare within ZONE_NUMBER_TOLERANCE
 * (the device's float-widened read-back), every other field exactly.
 */
export function zonesEqual(a: readonly MaskingZone[], b: readonly MaskingZone[]): boolean {
  return zoneListsEqual(a, b, sameZone)
}

/** Two zones with the same id, label, enabled flag and type, and a rectangle that reads back the same. */
export function sameZone(a: MaskingZone, b: MaskingZone): boolean {
  return (
    a.type === b.type &&
    near(a.pixelateSize, b.pixelateSize) &&
    near(a.blurRadius, b.blurRadius) &&
    sameEditableZone(a, b)
  )
}

/** Two rectangles whose four fields each differ by less than a rounding step. */
export function sameRect(a: ZoneRect, b: ZoneRect): boolean {
  return near(a.x, b.x) && near(a.y, b.y) && near(a.width, b.width) && near(a.height, b.height)
}

// ── Sub-region polygons (issue #36) ────────────────────────────────────
// A main zone is a label + flag (and, for masking, a treatment) over one
// or more disconnected sub-region rings. A rectangle is the 4-point ring
// its corners spell, so every pre-polygon zone/list keeps working: a zone
// without `polygons` reads as its one rectangle ring. Points are
// normalized picture fractions, top-left origin — the same space as the
// rectangle fields, which the editor keeps mirrored from the first ring's
// bounds so older clients still see a rectangle.

/** The rectangle a zone's legacy fields describe, as a polygon ring. */
export function rectPolygonOf(zone: { id: string } & ZoneRect): ZonePolygon {
  return {
    id: `${zone.id}#0`,
    points: [
      { x: zone.x, y: zone.y },
      { x: zone.x + zone.width, y: zone.y },
      { x: zone.x + zone.width, y: zone.y + zone.height },
      { x: zone.x, y: zone.y + zone.height },
    ],
  }
}

/** A zone's sub-region rings: its `polygons` when carried, else its one legacy rectangle. */
export function zonePolygonsOf(zone: { id: string; polygons?: ZonePolygon[] } & ZoneRect): ZonePolygon[] {
  return zone.polygons && zone.polygons.length > 0 ? zone.polygons : [rectPolygonOf(zone)]
}

/** The union bounds of a zone's sub-regions — the rectangle a list row quotes. */
export function zoneBBoxOf(zone: { id: string; polygons?: ZonePolygon[] } & ZoneRect): ZoneRect {
  let box: ZoneRect | null = null
  for (const polygon of zonePolygonsOf(zone)) {
    const b = polygonBBox(polygon.points)
    if (!b) continue
    box = box === null ? b : unionRect(box, b)
  }
  return box ?? clampZone(zone)
}

function unionRect(a: ZoneRect, b: ZoneRect): ZoneRect {
  const x = Math.min(a.x, b.x)
  const y = Math.min(a.y, b.y)
  return {
    x,
    y,
    width: Math.max(a.x + a.width, b.x + b.width) - x,
    height: Math.max(a.y + a.height, b.y + b.height) - y,
  }
}

/** A ring's axis-aligned bounds, or null with no points. */
export function polygonBBox(points: readonly ZonePoint[]): ZoneRect | null {
  if (points.length === 0) return null
  let minX = Infinity
  let minY = Infinity
  let maxX = -Infinity
  let maxY = -Infinity
  for (const p of points) {
    if (p.x < minX) minX = p.x
    if (p.y < minY) minY = p.y
    if (p.x > maxX) maxX = p.x
    if (p.y > maxY) maxY = p.y
  }
  return { x: minX, y: minY, width: maxX - minX, height: maxY - minY }
}

/** Shoelace area in normalized units² (0 for fewer than 3 points). */
export function polygonArea(points: readonly ZonePoint[]): number {
  if (points.length < 3) return 0
  let sum = 0
  for (let i = 0; i < points.length; i++) {
    const a = points[i]
    const b = points[(i + 1) % points.length]
    sum += a.x * b.y - b.x * a.y
  }
  return Math.abs(sum) / 2
}

/** Even-odd ray cast, half-open on y — the detector mask's twin rule. */
export function pointInPolygon(point: ZonePoint, points: readonly ZonePoint[]): boolean {
  let inside = false
  for (let i = 0, j = points.length - 1; i < points.length; j = i++) {
    const xi = points[i].x
    const yi = points[i].y
    const xj = points[j].x
    const yj = points[j].y
    if (yi > point.y !== yj > point.y) {
      const xCross = xi + ((point.y - yi) * (xj - xi)) / (yj - yi)
      if (point.x < xCross) inside = !inside
    }
  }
  return inside
}

/**
 * A ring brought inside the frame's rules: points clamped to 0..1,
 * consecutive duplicates (and a closing repeat of the first point)
 * collapsed. Null below 3 points — that is a tap, not a sub-region.
 */
export function normalizeRing(points: readonly ZonePoint[]): ZonePoint[] | null {
  const out: ZonePoint[] = []
  for (const point of points) {
    const clamped = clampPoint(point)
    if (!clamped) continue
    const last = out[out.length - 1]
    if (last && last.x === clamped.x && last.y === clamped.y) continue
    out.push(clamped)
    if (out.length >= MAX_RING_POINTS) break
  }
  if (out.length > 1 && out[0].x === out[out.length - 1].x && out[0].y === out[out.length - 1].y) out.pop()
  return out.length >= 3 ? out : null
}

/** The most vertices a sub-region may carry — the device policy's twin cap. */
export const MAX_RING_POINTS = 64

/** The smallest sub-region area that still watches/paints something (normalized²). */
export const MIN_RING_AREA = 1e-7

/** Whether a ring may be saved: ≥3 points, real area, and not self-intersecting. */
export function isValidRing(points: readonly ZonePoint[]): boolean {
  const ring = normalizeRing(points)
  if (!ring) return false
  if (polygonArea(ring) < MIN_RING_AREA) return false
  return isSimpleRing(ring)
}

/** No two non-adjacent edges meet (touching counts) — a bowtie is not a sub-region. */
export function isSimpleRing(points: readonly ZonePoint[]): boolean {
  const n = points.length
  if (n < 3) return false
  for (let i = 0; i < n; i++) {
    for (let j = i + 1; j < n; j++) {
      if (j === i + 1) continue
      if (i === 0 && j === n - 1) continue
      if (segmentsMeet(points[i], points[(i + 1) % n], points[j], points[(j + 1) % n])) return false
    }
  }
  return true
}

function segmentsMeet(a: ZonePoint, b: ZonePoint, c: ZonePoint, d: ZonePoint): boolean {
  const dir = (p: ZonePoint, q: ZonePoint, r: ZonePoint) => (q.x - p.x) * (r.y - p.y) - (q.y - p.y) * (r.x - p.x)
  const d1 = dir(c, d, a)
  const d2 = dir(c, d, b)
  const d3 = dir(a, b, c)
  const d4 = dir(a, b, d)
  if (((d1 > 0 && d2 < 0) || (d1 < 0 && d2 > 0)) && ((d3 > 0 && d4 < 0) || (d3 < 0 && d4 > 0))) return true
  const on = (p: ZonePoint, q: ZonePoint, r: ZonePoint) =>
    r.x >= Math.min(p.x, q.x) && r.x <= Math.max(p.x, q.x) && r.y >= Math.min(p.y, q.y) && r.y <= Math.max(p.y, q.y)
  if (d1 === 0 && on(c, d, a)) return true
  if (d2 === 0 && on(c, d, b)) return true
  if (d3 === 0 && on(a, b, c)) return true
  if (d4 === 0 && on(a, b, d)) return true
  return false
}

/** The ring moved by (dx, dy), stopped at the frame so its bounds stay inside. */
export function translateRing(points: readonly ZonePoint[], dx: number, dy: number): ZonePoint[] {
  // Points outside the frame clamp in first — the overhang a slider stored
  // is cut, exactly as clampZone cuts a rectangle's (issue #36).
  const clamped = points.map((p) => ({ x: clamp(finite(p.x, 0), 0, 1), y: clamp(finite(p.y, 0), 0, 1) }))
  const box = polygonBBox(clamped)
  if (!box) return clamped
  const maxDx = Math.max(0, 1 - box.width)
  const maxDy = Math.max(0, 1 - box.height)
  const moveX = clamp(finite(dx, 0), -box.x, maxDx - box.x)
  const moveY = clamp(finite(dy, 0), -box.y, maxDy - box.y)
  return clamped.map((p) => ({ x: clamp(p.x + moveX, 0, 1), y: clamp(p.y + moveY, 0, 1) }))
}

/** The ring with one vertex moved to `point` (pinned inside the picture). */
export function moveRingVertex(points: readonly ZonePoint[], index: number, point: ZonePoint): ZonePoint[] {
  const pinned = clampPoint(point)
  if (!pinned || index < 0 || index >= points.length) return points.map((p) => ({ ...p }))
  return points.map((p, i) => (i === index ? pinned : { ...p }))
}

/**
 * The ring scaled so its bounds become `target` (through the frame rule):
 * the fine-tune fields' move — the shape survives, only its extent is
 * re-fit. A zero-width source keeps its points' relative place by
 * centring them in the target.
 */
export function scaleRingToBBox(points: readonly ZonePoint[], target: ZoneRect): ZonePoint[] {
  const box = polygonBBox(points)
  const into = clampZone(target)
  if (!box) return points.map((p) => ({ ...p }))
  const sx = box.width > 0 ? into.width / box.width : 0
  const sy = box.height > 0 ? into.height / box.height : 0
  return points.map((p) => ({
    x: clamp(into.x + (p.x - box.x) * sx, 0, 1),
    y: clamp(into.y + (p.y - box.y) * sy, 0, 1),
  }))
}

/** A ring snapped to the editor's four-decimal grid. */
export function roundRing(points: readonly ZonePoint[]): ZonePoint[] {
  return points.map((p) => ({
    x: clamp(round4(clamp(finite(p.x, 0), 0, 1)), 0, 1),
    y: clamp(round4(clamp(finite(p.y, 0), 0, 1)), 0, 1),
  }))
}

/** Two rings as the same sub-region: same id, points within the read-back tolerance. */
export function samePolygon(a: ZonePolygon, b: ZonePolygon): boolean {
  return (
    a.id === b.id &&
    a.points.length === b.points.length &&
    a.points.every((p, i) => near(p.x, b.points[i].x) && near(p.y, b.points[i].y))
  )
}

/**
 * [zone] rewritten over `polygons`, its legacy rectangle fields re-mirrored
 * from the first ring's bounds (the default rectangle when none survive).
 */
export function withPolygons<Z extends EditableZone>(zone: Z, polygons: ZonePolygon[]): Z {
  const first = polygons[0] ? polygonBBox(polygons[0].points) : null
  if (!first) {
    return { ...zone, polygons, x: 0, y: 0, width: ZONE_MIN_SIZE, height: ZONE_MIN_SIZE } as Z
  }
  // Editor-produced rings sit on the four-decimal grid (roundRing), so
  // their mirror is the clamped, rounded bounds — 0.9 + 0.1 reads as
  // width 0.1, not 0.09999999999999998. A finer-grained ring straight
  // from the device keeps the zone's stored rectangle fields verbatim:
  // an untouched zone must read back exactly as the device has it.
  const onGrid = polygons[0].points.every((pt) => round4(pt.x) === pt.x && round4(pt.y) === pt.y)
  if (!onGrid) return { ...zone, polygons } as Z
  const computed = clampZone(first)
  const mirror = (field: 'x' | 'y' | 'width' | 'height'): number =>
    Math.abs(zone[field] - computed[field]) <= 1e-9 ? zone[field] : round4(computed[field])
  return { ...zone, polygons, x: mirror('x'), y: mirror('y'), width: mirror('width'), height: mirror('height') } as Z
}

/** [zone] with its first sub-region scaled to `bbox` — the classic panels' slider move. */
export function withZoneBbox<Z extends EditableZone>(zone: Z, bbox: ZoneRect): Z {
  const rings = zonePolygonsOf(zone)
  if (rings.length === 0) return zone
  const scaled = roundRing(scaleRingToBBox(rings[0].points, bbox))
  return withPolygons(zone, [{ ...rings[0], points: scaled }, ...rings.slice(1)])
}

// ── Zone colours ───────────────────────────────────────────────────────
// Editor-only paint, stored on the main zone itself (issue #36): the
// console assigns one when a zone is drawn, so the colour travels with the
// zone — deleting a neighbour never recolours the rest, and more zones
// than the palette has entries still each get their own. A zone saved
// before colours were stored (blank) falls back to the palette by list
// position, which is what it wore before.

/** The editor palette, in assignment order. */
export const ZONE_COLORS: readonly string[] = [
  '#e11d48',
  '#2563eb',
  '#16a34a',
  '#d97706',
  '#9333ea',
  '#0891b2',
  '#db2777',
  '#65a30d',
]

/** The palette entry at `index`, wrapping past the last one. */
function paletteAt(index: number): string {
  const i = ((index % ZONE_COLORS.length) + ZONE_COLORS.length) % ZONE_COLORS.length
  return ZONE_COLORS[i]
}

/** The colour a main zone wears in the editor: its own, or the palette by position when blank. */
export function zoneColor(zone: { color?: string } | undefined, index: number): string {
  const stored = zone?.color?.trim()
  return stored ? stored : paletteAt(index)
}

/**
 * The colour a newly drawn zone takes: the first palette entry no existing
 * zone wears, so the common case never repeats. Past the palette's length
 * the colours necessarily repeat, so the new zone falls back to its own
 * position in the list.
 */
export function nextZoneColor(zones: readonly { color?: string }[]): string {
  const worn = new Set(zones.map((zone, index) => zoneColor(zone, index)))
  const free = ZONE_COLORS.find((color) => !worn.has(color))
  return free ?? paletteAt(zones.length)
}

// ── Commit queue ─────────────────────────────────────────────────────

/** A commit queue with at most one write on the wire. */
export interface LatestWinsQueue<T> {
  /**
   * Sends `value`, unless a commit is already in flight: then `value` (or
   * whichever was pushed latest) is held as the one trailing commit and
   * goes out as soon as the in-flight one settles. Returns immediately.
   */
  push(value: T): void
  /** True while a commit is in flight or held behind one. */
  busy(): boolean
  /** Resolves once nothing is in flight or held — immediately when idle. */
  idle(): Promise<void>
  /**
   * Drops a commit still held behind an in-flight one. The in-flight
   * commit is already on the wire and cannot be recalled.
   */
  drop(): void
}

/**
 * The latest-wins commit queue. Every edit of the masking zones wants to be
 * saved, and a drag can end twice a second: sent one by one, the writes
 * queue up and the device applies them in order long after the user has
 * moved on. Here only one is ever in flight; the edits arriving meanwhile
 * collapse into a single trailing commit that carries the latest value —
 * the only one the device needs, since each commit is the whole zone list.
 *
 * A failed commit is reported through `onError` and forgotten: it never
 * blocks the trailing commit, which still carries the user's latest edit.
 * The draft stays local to the editor, so the commit after a failure
 * simply sends that draft again — the retry is the next edit.
 */
export function createLatestWinsQueue<T>(
  commit: (value: T) => Promise<void>,
  onError: (error: unknown) => void = () => {},
): LatestWinsQueue<T> {
  let inFlight = false
  let held: { value: T } | null = null
  let waiters: Array<() => void> = []

  function settle(): void {
    inFlight = false
    if (held) {
      // The trailing commit takes the slot synchronously, so no caller ever
      // observes the queue idle between the two commits.
      const next = held
      held = null
      void send(next.value)
      return
    }
    const done = waiters
    waiters = []
    for (const resolve of done) resolve()
  }

  async function send(value: T) {
    inFlight = true
    try {
      await commit(value)
    } catch (error) {
      // A reporter that throws must not take the trailing commit down with it.
      try {
        onError(error)
      } catch {
        /* the report is best-effort; the queue goes on */
      }
    } finally {
      settle()
    }
  }

  return {
    push(value) {
      if (inFlight) {
        held = { value }
        return
      }
      void send(value)
    },
    busy() {
      return inFlight
    },
    idle() {
      if (!inFlight) return Promise.resolve()
      return new Promise<void>((resolve) => {
        waiters.push(resolve)
      })
    },
    drop() {
      held = null
    },
  }
}
