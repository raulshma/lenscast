import { createEffect, createSignal, onCleanup, type Accessor } from 'solid-js'
import { toCanvas } from 'qrcode'

/**
 * The share card's QR render chain, one factory consumed by the classic
 * `components/ShareCard.tsx` and the next kit panel
 * `components/next/views/system/cards/SharePanel.tsx` (the useCopyText
 * precedent: the factory owns the effect/cancellation choreography; the
 * skins keep only markup — the copy button already rides useCopyText in
 * both).
 *
 * When the effective URL target changes, the QR re-renders onto the
 * bound canvas; a render failure raises `qrError` (the skin swaps the
 * canvas for its error text), and a failure landing after the effect
 * was superseded or the owner disposed is dropped via the cancelled
 * flag, exactly as both hand-rolled copies did.
 *
 * Divergence kept skin-level, deliberately: quiet-zone margin. Classic
 * renders `margin: 1`; the next panel renders `margin: 4` because its
 * QR wrap is a paper plate, not a white card (see SharePanel). Margin
 * (and width) are therefore factory deps, not a resolved constant.
 */

export interface ShareQrDeps {
  /** The URL the QR encodes; re-renders whenever it changes to a non-empty value. */
  target: Accessor<string>
  /** Canvas quiet zone in modules. Default 1 (classic). */
  margin?: number
  /** Canvas edge length in px. Default 148 (both twins). */
  width?: number
  /** Render seam — production default is the qrcode package; tests inject a fake. */
  toCanvas?: typeof toCanvas
}

export interface ShareQr {
  qrError: Accessor<boolean>
  /** The bound canvas element, once the skin's ref runs. */
  canvas: Accessor<HTMLCanvasElement | undefined>
  /** The skin canvas's `ref` callback. */
  bindCanvas: (el: HTMLCanvasElement) => void
}

export function createShareQr(deps: ShareQrDeps): ShareQr {
  const renderCanvas = deps.toCanvas ?? toCanvas
  const margin = deps.margin ?? 1
  const width = deps.width ?? 148

  const [qrError, setQrError] = createSignal(false)
  let canvasEl: HTMLCanvasElement | undefined

  function bindCanvas(el: HTMLCanvasElement) {
    canvasEl = el
  }

  createEffect(() => {
    const target = deps.target()
    if (!target || !canvasEl) return
    let cancelled = false
    setQrError(false)
    renderCanvas(canvasEl, target, { width, margin, errorCorrectionLevel: 'M' })
      .catch(() => { if (!cancelled) setQrError(true) })
    onCleanup(() => { cancelled = true })
  })

  return {
    qrError,
    canvas: () => canvasEl,
    bindCanvas,
  }
}
