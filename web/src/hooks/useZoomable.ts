import { createSignal, onCleanup, onMount } from 'solid-js'
import { createTapWindow, SYNTHETIC_DBLCLICK_GRACE_MS } from '../lib/doubleTap'
import { SWIPE_SLOP_PX, swipeTargetForX, type SwipeTarget } from '../lib/previewSwipe'

/**
 * One vertical swipe in flight or just ended (issue #45): [id] is fresh per
 * swipe so the consumer re-anchors its start value per gesture, [dyPx] is
 * the finger's travel from touch-down (negative up), [heightPx] the stage
 * height the travel is measured against. `move` repeats per touchmove;
 * `end` fires once as the finger lifts (or a pinch/lock takes over).
 */
export interface VerticalSwipeDrag {
  id: number
  target: SwipeTarget
  dyPx: number
  heightPx: number
  phase: 'move' | 'end'
}

interface UseZoomableOptions {
  minScale?: number
  maxScale?: number
  initialScale?: number
  wheelZoomFactor?: number
  /**
   * False while the picture's gestures are locked — another surface owns
   * the pointer (the masking-zone editor draws on the picture). Absent or
   * true: the gestures run as they always have.
   */
  enabled?: () => boolean
  /**
   * A double tap on the picture (touch), and the double-click with it: the
   * live preview's full-screen toggle (issue #41; the monitoring deck since
   * issue #40). It fires on the second tap's touchend — inside that tap's
   * user activation, where `requestFullscreen` is allowed — and the
   * browser's own synthesized `dblclick` is ignored for a moment after, so
   * one gesture never fires twice. Absent: no handler, and double-click
   * zooms as it always did (the media viewer).
   */
  onDoubleTap?: () => void
  /**
   * A one-finger vertical swipe on the picture (issue #45): the preview's
   * fullscreen gamma (left half) / volume (right half) adjustment. It runs
   * ONLY at scale 1 — a zoomed picture's one-finger drag is the pan, and
   * the pan keeps it — and only while [verticalSwipeEnabled] reads true
   * (the preview passes its fullscreen bit). Absent: no swipe, the hook is
   * what it always was (the media viewer).
   */
  onVerticalSwipe?: (drag: VerticalSwipeDrag) => void
  /** Read at move time like [enabled]: false stands the swipe down. Absent = on. */
  verticalSwipeEnabled?: () => boolean
  /** The clock the tap window reads (ms, monotonic). Default: `performance.now`. */
  now?: () => number
}

interface UseZoomableReturn {
  scale: () => number
  zoomPercent: () => number
  translateX: () => number
  translateY: () => number
  isZoomed: () => boolean
  /** The style value the zoomed element carries — [zoomTransform], already applied. */
  transform: () => string
  containerRef: (el: HTMLElement | null) => void
  resetZoom: () => void
}

/**
 * The one CSS transform every zoomable surface carries, on the element the
 * hook's pan is measured against. The translate is written OUTSIDE the scale:
 * the pan is in screen pixels — content point `p` lands at `s·p + t`, which
 * is the convention the wheel / pinch anchor and the pan clamp are solved
 * for. Spelled the other way round (`scale() translate()`) the browser
 * multiplies the pan by the scale, and a picture zoomed at a corner slides
 * away from under the cursor as it magnifies (issue #41).
 */
export function zoomTransform(scale: number, translateX: number, translateY: number): string {
  return `translate(${translateX}px, ${translateY}px) scale(${scale})`
}

export function useZoomable(options: UseZoomableOptions = {}): UseZoomableReturn {
  const {
    minScale = 1,
    maxScale = 10,
    initialScale = 1,
    wheelZoomFactor = 0.1,
  } = options

  const [scale, setScale] = createSignal(initialScale)
  const [translateX, setTranslateX] = createSignal(0)
  const [translateY, setTranslateY] = createSignal(0)
  const isZoomed = () => scale() > 1

  let container: HTMLElement | null = null
  let isPanning = false
  let startX = 0
  let startY = 0
  let startTranslateX = 0
  let startTranslateY = 0
  let initialPinchDistance = 0
  let initialPinchScale = 1
  // The vertical-swipe candidate (issue #45): recorded at every one-finger
  // touch-down on the picture, activated past the slop on a vertical-dominant
  // move. Pan (zoomed) and pinch outrank it — see handleTouchMove.
  let swipeCandidate = false
  let swipeActive = false
  let swipeId = 0
  let swipeStartX = 0
  let swipeStartY = 0
  let swipeDy = 0
  let swipeHeight = 0
  let swipeTarget: SwipeTarget = 'gamma'

  // The double-tap window (lib/doubleTap) and the clock it reads — read
  // through the injected seam so a test can hold time still.
  const now = options.now ?? (() => performance.now())
  const taps = createTapWindow()
  // When the last touch double tap fired, for ignoring the dblclick the
  // browser synthesizes behind it.
  let lastDoubleTapAt = Number.NEGATIVE_INFINITY

  // The lock is read at event time and never tracked: the listeners stay
  // attached exactly as they are, and a locked handler returns before any
  // preventDefault, so wheel and touch scrolling run on as if the listeners
  // were not there. A pan that was in flight when the lock fell is dropped
  // on the first locked event — its mouseup / touchend is one of the events
  // the lock now swallows, and a stale pan would follow the pointer again
  // the next time the picture is zoomed.
  function locked(): boolean {
    if (options.enabled?.() !== false) return false
    isPanning = false
    swipeCandidate = false
    swipeActive = false
    return true
  }

  /** Closes an active swipe with its `end` beat (finger lift, pinch, lock takeover's next gesture re-anchors anyway). */
  function endSwipe() {
    if (swipeActive && options.onVerticalSwipe) {
      options.onVerticalSwipe({ id: swipeId, target: swipeTarget, dyPx: swipeDy, heightPx: swipeHeight, phase: 'end' })
    }
    swipeActive = false
    swipeCandidate = false
  }

  function getContainerBounds() {
    if (!container) return { width: 0, height: 0 }
    return {
      width: container.clientWidth,
      height: container.clientHeight,
    }
  }

  /**
   * True when an event landed on the picture itself — the container or the
   * zoomable content — and not on something riding above it. The container
   * carries overlays (a camera strip, the stats panel, the full-screen exit),
   * and a double-click on one of those is that control's business, not the
   * picture's gesture.
   */
  function onPicture(target: EventTarget | null): boolean {
    const element = target as Element | null
    if (!element || element === container) return true
    return typeof element.closest === 'function' && element.closest('.zoomable-content') !== null
  }

  function clampTranslate(tx: number, ty: number, currentScale: number) {
    const { width, height } = getContainerBounds()
    if (currentScale <= 1) return { x: 0, y: 0 }

    const maxTx = (width * (currentScale - 1)) / 2
    const maxTy = (height * (currentScale - 1)) / 2

    return {
      x: Math.max(-maxTx, Math.min(maxTx, tx)),
      y: Math.max(-maxTy, Math.min(maxTy, ty)),
    }
  }

  function handleWheel(e: WheelEvent) {
    if (locked()) return
    e.preventDefault()
    if (!container) return

    const rect = container.getBoundingClientRect()
    const mouseX = e.clientX - rect.left - rect.width / 2
    const mouseY = e.clientY - rect.top - rect.height / 2

    const delta = e.deltaY > 0 ? -wheelZoomFactor : wheelZoomFactor
    const currentScale = scale()
    const newScale = Math.max(minScale, Math.min(maxScale, currentScale + delta * currentScale))
    const scaleRatio = newScale / currentScale

    const newTx = mouseX - (mouseX - translateX()) * scaleRatio
    const newTy = mouseY - (mouseY - translateY()) * scaleRatio
    const clamped = clampTranslate(newTx, newTy, newScale)

    setScale(newScale)
    setTranslateX(clamped.x)
    setTranslateY(clamped.y)
  }

  function getTouchDistance(touches: TouchList) {
    const dx = touches[0].clientX - touches[1].clientX
    const dy = touches[0].clientY - touches[1].clientY
    return Math.sqrt(dx * dx + dy * dy)
  }

  function getTouchCenter(touches: TouchList) {
    return {
      x: (touches[0].clientX + touches[1].clientX) / 2,
      y: (touches[0].clientY + touches[1].clientY) / 2,
    }
  }

  function handleTouchStart(e: TouchEvent) {
    if (locked()) return
    if (e.touches.length === 2) {
      e.preventDefault()
      initialPinchDistance = getTouchDistance(e.touches)
      initialPinchScale = scale()
      // A pinch is no tap pair in the making — and no swipe in flight either.
      endSwipe()
      taps.cancel()
    } else if (e.touches.length === 1) {
      // A tap pair in the making — only on the picture, never on an overlay.
      const onPic = onPicture(e.target)
      if (onPic) taps.start(e.touches[0].clientX, e.touches[0].clientY, now())
      else taps.cancel()
      // The swipe candidate starts where the finger lands, on the picture only.
      swipeCandidate = onPic
      swipeStartX = e.touches[0].clientX
      swipeStartY = e.touches[0].clientY
      if (isZoomed()) {
        isPanning = true
        startX = e.touches[0].clientX
        startY = e.touches[0].clientY
        startTranslateX = translateX()
        startTranslateY = translateY()
      }
    } else {
      taps.cancel()
    }
  }

  function handleTouchMove(e: TouchEvent) {
    if (locked()) return
    if (e.touches.length === 2) {
      e.preventDefault()
      const currentDistance = getTouchDistance(e.touches)
      const scaleRatio = currentDistance / initialPinchDistance
      const newScale = Math.max(minScale, Math.min(maxScale, initialPinchScale * scaleRatio))

      const rect = container!.getBoundingClientRect()
      const center = getTouchCenter(e.touches)
      const centerX = center.x - rect.left - rect.width / 2
      const centerY = center.y - rect.top - rect.height / 2

      const currentScale = scale()
      const zoomRatio = newScale / currentScale
      const newTx = centerX - (centerX - translateX()) * zoomRatio
      const newTy = centerY - (centerY - translateY()) * zoomRatio
      const clamped = clampTranslate(newTx, newTy, newScale)

      setScale(newScale)
      setTranslateX(clamped.x)
      setTranslateY(clamped.y)
    } else if (e.touches.length === 1) {
      taps.move(e.touches[0].clientX, e.touches[0].clientY)
      if (isPanning) {
        e.preventDefault()
        const dx = e.touches[0].clientX - startX
        const dy = e.touches[0].clientY - startY
        const clamped = clampTranslate(startTranslateX + dx, startTranslateY + dy, scale())
        setTranslateX(clamped.x)
        setTranslateY(clamped.y)
        return
      }
      // The vertical swipe (issue #45) — only unzoomed (the pan above owns a
      // zoomed picture's drag), only while its gate reads true, only once the
      // travel is vertical-dominant past the slop. Activation cancels the tap
      // window: a drag is no tap pair in the making.
      if (!swipeCandidate || !options.onVerticalSwipe || options.verticalSwipeEnabled?.() === false) return
      const dx = e.touches[0].clientX - swipeStartX
      const dy = e.touches[0].clientY - swipeStartY
      if (!swipeActive) {
        if (Math.abs(dy) <= SWIPE_SLOP_PX || Math.abs(dy) <= Math.abs(dx)) return
        swipeActive = true
        swipeId += 1
        const rect = container!.getBoundingClientRect()
        swipeTarget = swipeTargetForX(e.touches[0].clientX - rect.left, rect.width)
        swipeHeight = container!.clientHeight || rect.height
        taps.cancel()
      }
      swipeDy = dy
      e.preventDefault()
      options.onVerticalSwipe({ id: swipeId, target: swipeTarget, dyPx: dy, heightPx: swipeHeight, phase: 'move' })
    }
  }

  function handleTouchEnd(e: TouchEvent) {
    if (locked()) return
    if (e.touches.length < 2) {
      initialPinchDistance = 0
    }
    if (e.touches.length === 0) {
      isPanning = false
      // A swipe that ran ends here — and takes its click with it, so the
      // tap-to-focus behind the lift never fires for an adjustment drag.
      if (swipeActive) {
        endSwipe()
        e.preventDefault()
        return
      }
      swipeCandidate = false
      // The double tap is judged as the last finger lifts — and fires right
      // here, on that touchend, while the tap's user activation is current.
      // The click it would synthesize is cancelled: the gesture has had its
      // effect, and the click would act a second time on whatever the
      // picture does with a tap (the operator deck's tap-to-focus).
      const lifted = e.changedTouches[0]
      if (lifted && taps.end(lifted.clientX, lifted.clientY, now()) && options.onDoubleTap) {
        e.preventDefault()
        lastDoubleTapAt = now()
        options.onDoubleTap()
      }
    }
  }

  function handleMouseDown(e: MouseEvent) {
    if (locked()) return
    if (e.button === 0 && isZoomed()) {
      isPanning = true
      startX = e.clientX
      startY = e.clientY
      startTranslateX = translateX()
      startTranslateY = translateY()
      e.preventDefault()
    }
  }

  function handleMouseMove(e: MouseEvent) {
    if (locked()) return
    if (isPanning) {
      const dx = e.clientX - startX
      const dy = e.clientY - startY
      const clamped = clampTranslate(startTranslateX + dx, startTranslateY + dy, scale())
      setTranslateX(clamped.x)
      setTranslateY(clamped.y)
    }
  }

  function handleMouseUp() {
    if (locked()) return
    isPanning = false
  }

  function resetZoom() {
    setScale(1)
    setTranslateX(0)
    setTranslateY(0)
  }

  function handleDblClick(e: MouseEvent) {
    if (locked()) return
    if (!onPicture(e.target)) return
    e.preventDefault()
    // With a double-tap handler aboard, the double-click is the same
    // gesture — and a dblclick the browser synthesizes from a touch double
    // tap lands just after that tap's touchend: ignored, the gesture
    // already fired on the second tap.
    if (options.onDoubleTap) {
      if (now() - lastDoubleTapAt <= SYNTHETIC_DBLCLICK_GRACE_MS) return
      options.onDoubleTap()
      return
    }
    if (isZoomed()) {
      resetZoom()
    } else {
      if (!container) return
      const rect = container.getBoundingClientRect()
      const clickX = e.clientX - rect.left - rect.width / 2
      const clickY = e.clientY - rect.top - rect.height / 2
      const newScale = 2.5
      // The clicked point stays under the cursor: it sits `c` from the
      // center and must land there again at the new scale, so `s·c + t = c`.
      const clamped = clampTranslate(clickX * (1 - newScale), clickY * (1 - newScale), newScale)
      setScale(newScale)
      setTranslateX(clamped.x)
      setTranslateY(clamped.y)
    }
  }

  onMount(() => {
    if (!container) return
    container.addEventListener('wheel', handleWheel, { passive: false })
    container.addEventListener('touchstart', handleTouchStart, { passive: false })
    container.addEventListener('touchmove', handleTouchMove, { passive: false })
    container.addEventListener('touchend', handleTouchEnd)
    container.addEventListener('mousedown', handleMouseDown)
    container.addEventListener('mousemove', handleMouseMove)
    container.addEventListener('mouseup', handleMouseUp)
    container.addEventListener('dblclick', handleDblClick)
  })

  onCleanup(() => {
    if (!container) return
    container.removeEventListener('wheel', handleWheel)
    container.removeEventListener('touchstart', handleTouchStart)
    container.removeEventListener('touchmove', handleTouchMove)
    container.removeEventListener('touchend', handleTouchEnd)
    container.removeEventListener('mousedown', handleMouseDown)
    container.removeEventListener('mousemove', handleMouseMove)
    container.removeEventListener('mouseup', handleMouseUp)
    container.removeEventListener('dblclick', handleDblClick)
  })

  const containerRef = (el: HTMLElement | null) => {
    container = el
  }

  const zoomPercent = () => Math.round(scale() * 100)

  return {
    scale,
    zoomPercent,
    translateX,
    translateY,
    isZoomed,
    transform: () => zoomTransform(scale(), translateX(), translateY()),
    containerRef,
    resetZoom,
  }
}
