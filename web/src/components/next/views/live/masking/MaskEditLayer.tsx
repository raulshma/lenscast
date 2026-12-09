import { For, Index, Show, createEffect, createMemo, createSignal, onCleanup } from 'solid-js'
import type { NextState } from '../../../NextState'
import type { PreviewMedia } from '../../../../StreamPreview'
import { zoneEditActive, zoneEditSession } from '../../../../../lib/maskEditStore'
import type { AnyZoneEditSession } from '../../../../../lib/maskEditStore'
import {
  clampPoint,
  pointInPolygon,
  polygonBBox,
  sameRect,
  zoneColor,
  zonePolygonsOf,
  type EditableZone,
  type PixelSize,
  type ResizeHandle,
  type ZonePoint,
  type ZoneRect,
} from '../../../../../lib/maskingZonePolicy'
import { t } from '../../../../../lib/i18n'
import { intrinsicSize, isMjpegImage, measurePicture, type ClientBox, type Measurement } from '../pictureMeasure'

/**
 * The zone editor's picture layer: the surface the zones are drawn, moved
 * and resized on, over the Live stage's picture. One layer serves both
 * kinds the stage can edit — privacy masks and motion detection areas —
 * because drawing a rectangle on a picture is the same operation either
 * way; the words come from the session's kind. It keeps its `Mask` name for
 * the reason the bar does: the masking editor's layer first, now the zone
 * editor's.
 *
 * It renders only while an edit is active and its session is published
 * (maskEditStore); the Live view creates the session and owns its lifetime.
 * The draft, the frame rule and the saves all live in the session — this
 * file is pixels: where the picture is on screen, where the pointer is on
 * the picture, and which of the session's gestures that means.
 *
 * The root fills the preview container and ignores the pointer. The one
 * interactive part is `.nx-mask-picture`, sized to the picture itself — the
 * contain-fit rectangle of the frame inside the media element's box — so a
 * zone at 50% of the picture is at 50% of what the device masks,
 * letterboxing or not. Zones are positioned in percentages of that
 * rectangle, so a drag never needs a re-measure: one fresh measurement is
 * taken when a gesture starts and kept until it ends.
 */

export interface MaskEditLayerProps {
  /** The app's shared state — what the editor's session was created from. */
  state: NextState
  /** The mounted media element of the rung on stage; undefined while none is. */
  media: () => PreviewMedia | undefined
}

export default function MaskEditLayer(props: MaskEditLayerProps) {
  // Armed but not yet answered (the Live view has not published its
  // session), or finished: there is nothing to draw.
  const session = createMemo(() => (zoneEditActive() ? zoneEditSession() : null))
  // A modal over the stage — the shortcuts help — covers the picture and
  // leaves the focus exactly where it was: on this picture, if the operator
  // was mid-edit. While it is up its keys are its own: the Escape that
  // closes it must not also step the editor back, and nothing may be
  // nudged or removed behind it.
  const covered = () => props.state.showShortcuts()
  // Keyed: a new session is a new editor, from a clean slate.
  return (
    <Show when={!props.state.isViewer() && session() ? session() : null} keyed>
      {(editor) => <MaskEditPicture editor={editor} media={() => props.media()} covered={covered} />}
    </Show>
  )
}

// ── The picture, on screen ───────────────────────────────────────────
// Measured by pictureMeasure.ts, which the motion overlay shares: the
// MJPEG rung's <img> is the one measuring surface, and no other rung is.

/** A fraction of the picture, as a CSS length. */
const pct = (fraction: number): string => `${fraction * 100}%`

/** A fraction of the picture, as a whole percent — the readout's unit. */
const wholePct = (fraction: number): number => Math.round(fraction * 100)

/** The readout chip (24px), its gap from the rectangle (8px) and a margin: less room than this below flips it above. */
const READOUT_ROOM = 40

/** Draft vertex radius in the preview's 0..100 viewBox. */
const SVG_RADIUS = 1.1

function rectStyle(rect: ZoneRect): Record<string, string> {
  return { left: pct(rect.x), top: pct(rect.y), width: pct(rect.width), height: pct(rect.height) }
}

/** The ring's bounds, or its zone's rectangle when the ring is empty. */
function ringBBox(ring: { points: ZonePoint[] }, fallback: ZoneRect): ZoneRect {
  return polygonBBox(ring.points) ?? fallback
}

/** True when the ring is exactly its bounds' four corners, in any order. */
function isRectRing(ring: { points: ZonePoint[] }): boolean {
  if (ring.points.length !== 4) return false
  const box = polygonBBox(ring.points)
  if (!box) return false
  const corners = new Set([
    `${box.x},${box.y}`,
    `${box.x + box.width},${box.y}`,
    `${box.x + box.width},${box.y + box.height}`,
    `${box.x},${box.y + box.height}`,
  ])
  return ring.points.every((pt) => corners.has(`${pt.x},${pt.y}`))
}

/** A CSS clip-path for a non-rectangle ring, in percent of its own bounds. */
function ringClipPath(ring: { points: ZonePoint[] }): string | undefined {
  const box = polygonBBox(ring.points)
  if (!box || box.width <= 0 || box.height <= 0 || isRectRing(ring)) return undefined
  const parts = ring.points.map(
    (pt) => `${(((pt.x - box.x) / box.width) * 100).toFixed(3)}% ${(((pt.y - box.y) / box.height) * 100).toFixed(3)}%`,
  )
  return `polygon(${parts.join(', ')})`
}

/** A vertex handle's position inside its ring's bounds div, in percent. */
function vertexStyle(ring: { points: ZonePoint[] }, index: number): Record<string, string> {
  const box = polygonBBox(ring.points)
  const pt = ring.points[index]
  if (!box || !pt || box.width <= 0 || box.height <= 0) return { left: '0%', top: '0%' }
  return {
    left: pct((pt.x - box.x) / box.width),
    top: pct((pt.y - box.y) / box.height),
  }
}

/** The id of the zone an element belongs to — its box, or its label chip. */
const zoneIdOf = (el: Element | null): string | undefined =>
  el?.closest<HTMLElement>('[data-zone-id]')?.dataset.zoneId

/** True for an element inside the selected zone's label chip, which sits outside the zone's own box. */
const onLabel = (el: Element | null): boolean => el !== null && el.closest('.nx-mask-zone-label') !== null

/** The keys the picture answers for the selected zone: a focused zone takes them itself. */
const ZONE_KEYS: ReadonlySet<string> = new Set(['ArrowLeft', 'ArrowRight', 'ArrowUp', 'ArrowDown', 'Delete', 'Backspace'])

function MaskEditPicture(props: {
  editor: AnyZoneEditSession
  media: () => PreviewMedia | undefined
  /** True while a modal is over the picture: the keys are the modal's until it goes. */
  covered: () => boolean
}) {
  const editor = props.editor
  // The picture's last measurement; null until there is a picture.
  const [picture, setPicture] = createSignal<Measurement | null>(null)
  const [layerEl, setLayerEl] = createSignal<HTMLDivElement | null>(null)
  // Rows are keyed by zone id, so a zone keeps its element (and the focus,
  // when Tab reached it) through every edit of its rectangle.
  const zoneIds = createMemo(() => editor.zones().map((zone) => zone.id))

  /**
   * Where the picture is: the contain-fit rectangle of the media element's
   * frame size inside the element's own box — the stage letterboxes the
   * frame in it — taken twice, once in each of the two coordinate spaces
   * the layer works in (see Measurement).
   */
  function measure(): Measurement | null {
    return measurePicture(props.media(), layerEl())
  }

  /** Publishes a measurement, keeping the previous one when the picture has not moved. */
  function publish(next: Measurement | null): void {
    // A picture going away under the focus (a rung fell through, the element
    // lost its box) hands the focus on before it goes.
    if (next === null) handOffFocus()
    setPicture((prev) => (prev && next && sameRect(prev.rect, next.rect) ? prev : next))
  }

  // ── The focus, when the picture goes ─────────────────────────────────
  // The surface is the editor's keys — and it can unmount under the focus:
  // the edit finishing, or the measurement lost. Left alone, the focus drops
  // to <body> and the keyboard flow dies. Where it lands instead:
  let surfaceEl: HTMLDivElement | null = null

  /**
   * The edit bar's Done button while the edit is still open (the measurement
   * was lost; the bar stays), else the Live view's root — which outlives the
   * edit, so a finish keeps the focus. Both are chrome classes the Live
   * view's own tests pin, not styling details. `tabindex="-1"` on the root
   * makes it focusable without joining the tab order.
   */
  function focusAfterPicture(): void {
    const done = zoneEditActive() ? document.querySelector<HTMLElement>('.nx-mask-bar .nx-btn-primary') : null
    ;(done ?? document.querySelector<HTMLElement>('.nx-view-flush'))?.focus()
  }

  /** Moves the focus out of the picture — only when the picture held it. */
  function handOffFocus(): void {
    const el = surfaceEl
    const active = document.activeElement
    if (!el || !active || active === document.body) return
    if (active !== el && !el.contains(active)) return
    focusAfterPicture()
  }

  // The edit finishing unmounts the picture with the whole editor.
  onCleanup(handOffFocus)

  // ── Gestures ──
  // The press that drives the gesture in flight: its pointer, and the box it
  // maps against. Non-null exactly while this layer owns a drag — the same
  // window-listener pattern as the mini-player's (StreamPipHost): the drag
  // survives the pointer leaving the picture, with pointer capture as the
  // extra keep-alive.
  let drag: { pointerId: number; box: ClientBox } | null = null

  /** A gesture keeps the box it started with; every other trigger waits for it to end. */
  function remeasure(): void {
    if (drag) return
    publish(measure())
  }

  // An MJPEG <img> fires `load` on every frame. Only a frame of a new size
  // can move the picture's box, so the rest are turned away without a measurement.
  let loadedSize: PixelSize | null = null
  function onLoad(): void {
    const el = props.media()
    if (!el) return
    const size = intrinsicSize(el)
    if (loadedSize && loadedSize.width === size.width && loadedSize.height === size.height) return
    loadedSize = size
    remeasure()
  }

  // The picture's box follows the media element: measured when the element
  // changes, and re-measured by everything that can move it — the element's
  // own size (ResizeObserver, the frame arriving), the window, and the
  // element's transform settling (the preview's zoom reset animates it).
  createEffect(() => {
    const el = props.media()
    // Only the MJPEG <img> is a surface (isMjpegImage): the ladder falling
    // to another rung mid-edit is the no-media case — the waiting chip,
    // every gesture locked — never a re-measure onto a frame the device
    // does not mask.
    if (!el || !isMjpegImage(el)) {
      loadedSize = null
      publish(null)
      return
    }
    // The size the element already has counts as loaded: a stream that was
    // playing before the edit opened keeps firing `load` for frames of it.
    loadedSize = intrinsicSize(el)
    el.addEventListener('load', onLoad)
    el.addEventListener('loadedmetadata', remeasure)
    el.addEventListener('resize', remeasure)
    el.addEventListener('transitionend', remeasure)
    remeasure()
    let observer: ResizeObserver | undefined
    if (typeof ResizeObserver !== 'undefined') {
      observer = new ResizeObserver(remeasure)
      observer.observe(el)
      const host = layerEl()
      if (host) observer.observe(host)
    }
    onCleanup(() => {
      el.removeEventListener('load', onLoad)
      el.removeEventListener('loadedmetadata', remeasure)
      el.removeEventListener('resize', remeasure)
      el.removeEventListener('transitionend', remeasure)
      observer?.disconnect()
    })
  })

  window.addEventListener('resize', remeasure)
  onCleanup(() => window.removeEventListener('resize', remeasure))

  /** A pointer position on the picture, normalized and pinned inside it. */
  function pointAt(e: { clientX: number; clientY: number }, box: ClientBox): ZonePoint {
    return clampPoint({ x: (e.clientX - box.left) / box.width, y: (e.clientY - box.top) / box.height }) ?? { x: 0, y: 0 }
  }

  /**
   * The topmost sub-region under a point of the picture: the last zone of
   * the list wins, and within it the last ring. A point on a vertex-count
   * ring tests point-in-polygon; the ring's bounds are the element the
   * pointer can land on, the ring itself is the hit.
   */
  function polygonAt(point: ZonePoint): { zone: EditableZone; polygonId: string } | null {
    const zones = editor.zones()
    for (let i = zones.length - 1; i >= 0; i--) {
      const zone = zones[i]
      const rings = zonePolygonsOf(zone)
      for (let j = rings.length - 1; j >= 0; j--) {
        if (pointInPolygon(point, rings[j].points)) return { zone, polygonId: rings[j].id }
      }
    }
    return null
  }

  /** The first sub-region of a zone by id (the label chip's ring). */
  function firstPolygonId(zoneId: string): string | undefined {
    const zone = editor.zones().find((item) => item.id === zoneId)
    return zone ? zonePolygonsOf(zone)[0]?.id : undefined
  }

  function onDragMove(e: PointerEvent): void {
    if (!drag || e.pointerId !== drag.pointerId) return
    // Ended some other way (Escape, Done): the listeners go with it.
    if (!editor.gesture()) {
      stopGesture()
      return
    }
    editor.dragTo(pointAt(e, drag.box))
  }

  function onDragEnd(e: PointerEvent): void {
    if (!drag || e.pointerId !== drag.pointerId) return
    editor.endGesture()
    stopGesture()
  }

  function onDragCancel(e: PointerEvent): void {
    if (!drag || e.pointerId !== drag.pointerId) return
    editor.cancelGesture()
    stopGesture()
  }

  /** Lets go of the drag: the window listeners go, and the box — held still through the gesture — catches up. */
  function stopGesture(): void {
    window.removeEventListener('pointermove', onDragMove)
    window.removeEventListener('pointerup', onDragEnd)
    window.removeEventListener('pointercancel', onDragCancel)
    drag = null
    publish(measure())
  }
  onCleanup(() => {
    window.removeEventListener('pointermove', onDragMove)
    window.removeEventListener('pointerup', onDragEnd)
    window.removeEventListener('pointercancel', onDragCancel)
  })

  function startGesture(e: PointerEvent, surface: HTMLDivElement, box: ClientBox, begin: () => void): void {
    begin()
    if (!editor.gesture()) return
    drag = { pointerId: e.pointerId, box }
    window.addEventListener('pointermove', onDragMove)
    window.addEventListener('pointerup', onDragEnd)
    window.addEventListener('pointercancel', onDragCancel)
    try {
      surface.setPointerCapture(e.pointerId)
    } catch {
      /* pointer capture unavailable */
    }
  }

  function onPointerDown(e: PointerEvent): void {
    // Secondary buttons are not the editor's.
    if (e.button !== 0) return
    if (drag) {
      // A second pointer while a drag runs is ignored. The dragging pointer
      // itself pressing again means its release never arrived: that gesture
      // is dropped, and this press is a fresh one.
      if (e.pointerId !== drag.pointerId) return
      editor.cancelGesture()
      stopGesture()
    }
    const surface = e.currentTarget as HTMLDivElement
    const found = measure()
    if (!found) {
      publish(null)
      return
    }
    // One fresh measurement for the whole gesture.
    publish(found)
    const box = found.client
    surface.focus({ preventScroll: true })
    e.preventDefault()
    const point = pointAt(e, box)
    const target = e.target as Element | null
    // A handle on the selected ring. On a rectangle ring the corner
    // handles keep their resize meaning (the opposite corner stays put,
    // the drag never flips past its partner); elsewhere — a polygon's
    // vertices — the handle drags that vertex.
    const handleEl = target?.closest<HTMLElement>('[data-handle]')
    const handlePolygonId = target?.closest<HTMLElement>('[data-polygon-id]')?.dataset.polygonId
    const selectedRing = editor.selectedPolygon()
    if (handleEl && handlePolygonId && editor.selectedPolygonId() === handlePolygonId && selectedRing && isRectRing(selectedRing)) {
      const handle = handleEl.dataset.handle
      const zoneId = zoneIdOf(handleEl)
      if (zoneId && handle) {
        startGesture(e, surface, box, () => editor.beginResize(zoneId, handle as ResizeHandle, point))
        return
      }
    }
    const vertexEl = target?.closest<HTMLElement>('[data-vertex]')
    if (vertexEl && handlePolygonId && editor.selectedPolygonId() === handlePolygonId) {
      const index = Number(vertexEl.dataset.vertex)
      if (Number.isInteger(index)) {
        startGesture(e, surface, box, () => editor.beginVertex(handlePolygonId, index, point))
        return
      }
    }
    // An explicitly armed draw owns the next press, including over an existing
    // zone; otherwise adding a second zone could only ever move the first.
    if (editor.drawing()) {
      if (editor.drawTool() === 'polygon') {
        // Click-by-click: each press is one point; the session closes the
        // ring when a click lands on the first point. No drag gesture —
        // the press itself is the point.
        editor.addPolygonPoint(point)
        return
      }
      startGesture(e, surface, box, () => editor.beginDraw(point))
      return
    }
    // The selected zone's label sits outside its own box: a press on it is a press on its first ring.
    const labelZoneId = onLabel(target) ? zoneIdOf(target) : undefined
    const labelPolygonId = labelZoneId ? firstPolygonId(labelZoneId) : undefined
    const hit = labelPolygonId ? { polygonId: labelPolygonId } : polygonAt(point)
    if (hit) {
      // Select first: a command is ignored once a gesture is in flight.
      startGesture(e, surface, box, () => editor.beginMovePolygon(hit.polygonId, point))
      return
    }
    editor.select(null)
  }

  // ── Keyboard ──
  const nudgeStep = (e: KeyboardEvent): number => (e.shiftKey ? 0.1 : 0.01)

  /** Escape steps back one thing at a time; with nothing left to step back from, it is Done. */
  function stepBack(): void {
    if (editor.gesture()) {
      editor.cancelGesture()
      stopGesture()
      return
    }
    if (editor.polygonDraft().length > 0) {
      editor.cancelPolygon()
      return
    }
    if (editor.drawing()) {
      editor.toggleDrawing()
      return
    }
    if (editor.selectedPolygonId() !== null) {
      editor.selectPolygon(editor.selectedId(), null)
      return
    }
    if (editor.selectedId() !== null) {
      editor.select(null)
      return
    }
    editor.finish()
  }

  function onKeyDown(e: KeyboardEvent): void {
    if (props.covered()) return
    // Ctrl / Alt / Meta belong to the browser and the OS; Shift is the wide step.
    if (e.ctrlKey || e.altKey || e.metaKey) return
    switch (e.key) {
      case 'ArrowLeft':
        e.preventDefault()
        editor.nudge(-nudgeStep(e), 0)
        return
      case 'ArrowRight':
        e.preventDefault()
        editor.nudge(nudgeStep(e), 0)
        return
      case 'ArrowUp':
        e.preventDefault()
        editor.nudge(0, -nudgeStep(e))
        return
      case 'ArrowDown':
        e.preventDefault()
        editor.nudge(0, nudgeStep(e))
        return
      case 'Delete':
      case 'Backspace': {
        e.preventDefault()
        // A held key must not walk down the list removing zone after zone.
        if (e.repeat) return
        const id = editor.selectedId()
        if (id === null) return
        const zone = editor.zones().find((item) => item.id === id)
        const polygonId = editor.selectedPolygonId()
        if (zone && polygonId && zonePolygonsOf(zone).length > 1) editor.removePolygon(polygonId)
        else editor.removeZone(id)
        // The removed zone may have held the focus (Tab reaches the zones):
        // back to the picture, so the keys keep landing on the editor.
        const surface = e.currentTarget as HTMLDivElement
        surface.focus({ preventScroll: true })
        return
      }
      case 'Enter':
        if (editor.drawTool() === 'polygon' && editor.polygonDraft().length > 0) {
          e.preventDefault()
          editor.finishPolygon()
        }
        return
      case 'Escape':
        e.preventDefault()
        stepBack()
        return
      default:
        return
    }
  }

  // ── Readouts ──
  /** The rectangle the gesture in flight is changing: the rubber band, or the zone being moved or resized. */
  const changing = createMemo<ZoneRect | null>(() => {
    const gesture = editor.gesture()
    if (!gesture) return null
    if (gesture.kind === 'draw') return editor.rubberBand()
    const zone = editor.zones().find((item) => item.id === gesture.zoneId)
    if (!zone) return null
    const rings = zonePolygonsOf(zone)
    const ring =
      gesture.kind === 'movePolygon' || gesture.kind === 'vertex'
        ? rings.find((item) => item.id === gesture.polygonId)
        : rings[0]
    return ring ? ringBBox(ring, zone) : zone
  })
  const rubberBand = createMemo(() => (editor.gesture()?.kind === 'draw' ? editor.rubberBand() : null))

  return (
    <div class="nx-mask-layer" ref={setLayerEl}>
      <Show
        when={picture()}
        fallback={
          <div class="nx-mask-waiting" role="status">
            {t(editor.kind.messages.waiting)}
          </div>
        }
      >
        {(measured) => (
          <div
            class="nx-mask-picture"
            ref={(el) => (surfaceEl = el)}
            classList={{ 'nx-mask-drawing': editor.drawing() }}
            role="application"
            aria-label={t(editor.kind.messages.title)}
            tabindex={0}
            style={{
              left: `${measured().rect.x}px`,
              top: `${measured().rect.y}px`,
              width: `${measured().rect.width}px`,
              height: `${measured().rect.height}px`,
            }}
            onPointerDown={onPointerDown}
            onKeyDown={onKeyDown}
          >
            <For each={zoneIds()}>
              {(id, index) => (
                <MaskZone editor={editor} zone={() => editor.zones().find((zone) => zone.id === id)} index={index} />
              )}
            </For>
            <Show when={rubberBand()}>
              {(band) => <div class="nx-mask-rubber" aria-hidden="true" style={rectStyle(band())} />}
            </Show>
            <Show when={editor.polygonDraft().length > 0}>
              <svg class="nx-mask-draft" viewBox="0 0 100 100" preserveAspectRatio="none" aria-hidden="true">
                <polyline points={editor.polygonDraft().map((pt) => `${pt.x * 100},${pt.y * 100}`).join(' ')} />
                <For each={editor.polygonDraft()}>
                  {(pt) => <circle cx={pt.x * 100} cy={pt.y * 100} r={SVG_RADIUS} />}
                </For>
              </svg>
            </Show>
            <Show when={changing()}>
              {(changed) => (
                <MaskReadout rect={changed} pictureHeight={() => measured().rect.height} dimsKey={editor.kind.messages.dims} />
              )}
            </Show>
          </div>
        )}
      </Show>
    </div>
  )
}

// ── The live readout ─────────────────────────────────────────────────

/**
 * `W% × H%` of the rectangle the gesture in flight is changing. Below the
 * rectangle while there is room; at the picture's bottom edge it flips
 * above — to the corner opposite the selected zone's label, which sits at
 * the other one, so the two chips never meet.
 */
function MaskReadout(props: { rect: () => ZoneRect; pictureHeight: () => number; dimsKey: string }) {
  const above = createMemo(() => {
    const rect = props.rect()
    return props.pictureHeight() * (1 - rect.y - rect.height) < READOUT_ROOM
  })
  const left = createMemo(() => above() && props.rect().x > 0.5)
  return (
    <div
      class="nx-mask-dims nx-mono"
      classList={{ 'nx-mask-dims-above': above(), 'nx-mask-dims-left': left() }}
      aria-hidden="true"
      style={{
        left: pct(left() ? props.rect().x : props.rect().x + props.rect().width),
        top: pct(above() ? props.rect().y : props.rect().y + props.rect().height),
      }}
    >
      {t(props.dimsKey, { w: wholePct(props.rect().width), h: wholePct(props.rect().height) })}
    </div>
  )
}

// ── One main zone ──────────────────────────────────────────────────────

/** Corner names for a rectangle ring's vertices, in ring order (TL, TR, BR, BL). */
const CORNER_HANDLES = ['nw', 'ne', 'se', 'sw'] as const

function MaskZone(props: { editor: AnyZoneEditSession; zone: () => EditableZone | undefined; index: () => number }) {
  const zoneSelected = () => props.editor.selectedId() === props.zone()?.id
  const name = () => {
    const zone = props.zone()
    if (!zone) return ''
    // A named zone speaks for itself; an unnamed one is "Zone n" in the kind's words.
    return zone.label || t(props.editor.kind.messages.zoneName, { n: props.index() + 1 })
  }
  return (
    <Show when={props.zone()}>
      {(zone) => (
        <Index each={zonePolygonsOf(zone())}>
          {(ring, ringIndex) => {
            const selected = () => props.editor.selectedPolygonId() === ring().id
            const box = () => ringBBox(ring(), zone())
            const clip = ringClipPath(ring())
            const isRect = isRectRing(ring())
            return (
              <div
                class="nx-mask-zone"
                classList={{
                  'nx-mask-zone-selected': selected(),
                  'nx-mask-zone-disabled': !zone().enabled,
                }}
                role="button"
                tabindex={0}
                aria-pressed={selected()}
                aria-label={name()}
                data-zone-id={zone().id}
                data-polygon-id={ring().id}
                style={{
                  ...rectStyle(box()),
                  ...(clip ? { 'clip-path': clip } : {}),
                  '--zone-color': zoneColor(zone(), props.index()),
                } as Record<string, string>}
                onKeyDown={(e) => {
                  // A keyboard press on the focused ring selects it; the
                  // pointer path selects from the picture's own handler.
                  if (e.key === 'Enter' || e.key === ' ') {
                    e.preventDefault()
                    e.stopPropagation()
                    props.editor.selectPolygon(zone().id, ring().id)
                    return
                  }
                  // The keys the picture acts on with the selected ring act on
                  // the ring that has the focus: select it, and let the key bubble.
                  if (ZONE_KEYS.has(e.key)) props.editor.selectPolygon(zone().id, ring().id)
                }}
              >
                <Show when={selected() && ringIndex === 0}>
                  <span
                    class="nx-mask-zone-label"
                    classList={{
                      'nx-mask-zone-label-inside': box().y < 0.1,
                      'nx-mask-zone-label-right': box().x > 0.5,
                    }}
                  >
                    {name()}
                  </span>
                </Show>
                <Show when={selected()}>
                  <For each={ring().points}>
                    {(pt, vertexIndex) => (
                      <span
                        class="nx-mask-vertex"
                        data-vertex={vertexIndex()}
                        data-polygon-id={ring().id}
                        {...(isRect && vertexIndex() < 4 ? { 'data-handle': CORNER_HANDLES[vertexIndex()] } : {})}
                        aria-hidden="true"
                        style={vertexStyle(ring(), vertexIndex())}
                      />
                    )}
                  </For>
                </Show>
              </div>
            )
          }}
        </Index>
      )}
    </Show>
  )
}
