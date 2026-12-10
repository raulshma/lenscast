// @vitest-environment jsdom
import { afterEach, describe, expect, it, vi } from 'vitest'
import { cleanup, render } from '@solidjs/testing-library'
import { createSignal, type Accessor, type Setter } from 'solid-js'
import { createShareQr, type ShareQr, type ShareQrDeps } from './useShareQr'

/**
 * The shared QR render chain (the useCopyText factory pattern) against an
 * injected toCanvas seam: renders on the bound canvas with the twins'
 * options, raises qrError on failure, and drops failures that land after
 * the effect was superseded/disposed. Margin stays a skin dep (classic
 * 1, next 4) — both are pinned here.
 */

type ToCanvasFn = NonNullable<ShareQrDeps['toCanvas']>

function mountQr(overrides: Partial<Omit<ShareQrDeps, 'target'>> = {}, initialTarget = 'http://192.168.1.20:8080/') {
  let qr!: ShareQr
  let setTarget!: Setter<string>
  const view = render(() => {
    const [targetSig, setTargetSig] = createSignal(initialTarget)
    setTarget = setTargetSig
    qr = createShareQr({ target: targetSig as Accessor<string>, ...overrides })
    return <canvas ref={qr.bindCanvas} data-testid="qr" />
  })
  return { qr: () => qr, setTarget: (v: string) => setTarget(v), view }
}

function deferred() {
  let resolve!: (v: void) => void
  let reject!: (r?: unknown) => void
  const promise = new Promise<void>((res, rej) => { resolve = res; reject = rej })
  return { promise, resolve, reject }
}

afterEach(() => {
  cleanup()
  vi.restoreAllMocks()
})

describe('createShareQr', () => {
  it('renders the target onto the bound canvas with the classic defaults (width 148, margin 1)', async () => {
    const toCanvas = vi.fn(async () => {}) as unknown as ToCanvasFn
    const { qr, view } = mountQr({ toCanvas })

    await vi.waitFor(() => expect(toCanvas).toHaveBeenCalledTimes(1))
    const canvas = view.container.querySelector('canvas')
    expect(canvas).not.toBeNull()
    expect(toCanvas).toHaveBeenCalledWith(canvas, 'http://192.168.1.20:8080/', {
      width: 148,
      margin: 1,
      errorCorrectionLevel: 'M',
    })
    expect(qr().canvas()).toBe(canvas)
    expect(qr().qrError()).toBe(false)
  })

  it('honours the next panel margin dep (4) and re-renders when the target changes', async () => {
    const toCanvas = vi.fn(async () => {}) as unknown as ToCanvasFn
    const { setTarget } = mountQr({ toCanvas, margin: 4 })

    await vi.waitFor(() => expect(toCanvas).toHaveBeenCalledTimes(1))
    expect(toCanvas).toHaveBeenLastCalledWith(expect.anything(), expect.anything(), {
      width: 148,
      margin: 4,
      errorCorrectionLevel: 'M',
    })

    setTarget('http://10.0.0.2:8080/')
    await vi.waitFor(() => expect(toCanvas).toHaveBeenCalledTimes(2))
    expect(toCanvas).toHaveBeenLastCalledWith(expect.anything(), 'http://10.0.0.2:8080/', expect.anything())
  })

  it('a render failure raises qrError (the skins swap in their error text)', async () => {
    const toCanvas = vi.fn(async () => { throw new Error('too long') }) as unknown as ToCanvasFn
    const { qr } = mountQr({ toCanvas })

    await vi.waitFor(() => expect(qr().qrError()).toBe(true))
  })

  it('a failure landing after unmount is dropped by the cancelled flag', async () => {
    const pending = deferred()
    const toCanvas = vi.fn(() => pending.promise) as unknown as ToCanvasFn
    const { qr, view } = mountQr({ toCanvas })
    await vi.waitFor(() => expect(toCanvas).toHaveBeenCalledTimes(1))

    view.unmount()
    pending.reject(new Error('late failure'))
    await new Promise((r) => setTimeout(r, 0))
    await new Promise((r) => setTimeout(r, 0))
    // The cancelled guard swallowed it (and nothing threw against a dead owner).
    expect(qr().qrError()).toBe(false)
  })

  it('an empty target renders nothing', async () => {
    const toCanvas = vi.fn(async () => {}) as unknown as ToCanvasFn
    mountQr({ toCanvas }, '')
    await new Promise((r) => setTimeout(r, 0))
    expect(toCanvas).not.toHaveBeenCalled()
  })
})
