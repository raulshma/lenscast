import { describe, expect, it, vi } from 'vitest'
import { runGuarded } from './runGuarded'

/**
 * The one busy-guard choreography (lib/runGuarded) behind the deterrence
 * toggles, the security model download, and the push enable/disable verbs,
 * exercised directly over plain accessor/setter closures: the latch sets
 * synchronously and releases in a finally, a busy or read-only latch refuses
 * without touching the action or the start hook, `onStart` runs after the
 * latch and before the action, and failures swallow unless `onError` routes
 * them (the caller then owns the wording — push maps them to its message).
 */

function deferred<T>() {
  let resolve!: (value: T) => void
  let reject!: (reason?: unknown) => void
  const promise = new Promise<T>((res, rej) => {
    resolve = res
    reject = rej
  })
  return { promise, resolve, reject }
}

/** A Solid-signal-pair stand-in: the setter records every write and moves the latch. */
function latch(initial = false) {
  let value = initial
  const setBusy = vi.fn((v: boolean) => {
    value = v
  })
  return { busy: () => value, setBusy, isBusy: () => value }
}

describe('runGuarded', () => {
  it('latches busy for the action, runs onStart after the latch and before the action, and releases after success', async () => {
    const order: string[] = []
    // Wrap the real latch setter so the read inside the action sees the latch.
    const tracked = latch()
    const recordingSetBusy = (v: boolean) => {
      order.push(`busy:${v}`)
      tracked.setBusy(v)
    }

    await runGuarded(
      {
        busy: tracked.busy,
        setBusy: recordingSetBusy,
        onStart: () => {
          order.push('start')
        },
      },
      async () => {
        order.push(`action:${tracked.isBusy()}`)
      },
    )

    expect(order).toEqual(['busy:true', 'start', 'action:true', 'busy:false'])
    expect(tracked.isBusy()).toBe(false)
  })

  it('blocks a concurrent call while one is in flight, without running its start hook or action', async () => {
    const gate = deferred<string>()
    const { busy, setBusy, isBusy } = latch()
    const onStart = vi.fn()
    const action = vi.fn(() => gate.promise)

    const first = runGuarded({ busy, setBusy, onStart }, action)
    expect(isBusy()).toBe(true)
    expect(action).toHaveBeenCalledTimes(1)

    await runGuarded({ busy, setBusy, onStart }, action)
    expect(action).toHaveBeenCalledTimes(1)
    expect(onStart).toHaveBeenCalledTimes(1)

    gate.resolve('done')
    await first
    expect(isBusy()).toBe(false)
    expect(action).toHaveBeenCalledTimes(1)
  })

  it('an already-busy latch refuses without touching the setter, start hook, or action', async () => {
    const { busy, setBusy } = latch(true)
    const onStart = vi.fn()
    const action = vi.fn(async () => {})

    await runGuarded({ busy, setBusy, onStart }, action)

    expect(action).not.toHaveBeenCalled()
    expect(onStart).not.toHaveBeenCalled()
    expect(setBusy).not.toHaveBeenCalled()
  })

  it('readOnly blocks the action, the start hook, and any latch write', async () => {
    const { busy, setBusy, isBusy } = latch()
    const onStart = vi.fn()
    const action = vi.fn(async () => {})

    await runGuarded({ busy, setBusy, readOnly: () => true, onStart }, action)

    expect(action).not.toHaveBeenCalled()
    expect(onStart).not.toHaveBeenCalled()
    expect(setBusy).not.toHaveBeenCalled()
    expect(isBusy()).toBe(false)
  })

  it('swallows a rejection when no onError is given, and still releases busy', async () => {
    const { busy, setBusy, isBusy } = latch()

    await expect(
      runGuarded({ busy, setBusy }, async () => {
        throw new Error('device busy')
      }),
    ).resolves.toBeUndefined()

    expect(isBusy()).toBe(false)
    expect(setBusy).toHaveBeenCalledWith(true)
    expect(setBusy).toHaveBeenLastCalledWith(false)
  })

  it('routes a rejection to onError with the exact error, resolves, and releases busy', async () => {
    const { busy, setBusy, isBusy } = latch()
    const onError = vi.fn()
    const failure = new Error('offline')

    await expect(
      runGuarded({ busy, setBusy, onError }, async () => {
        throw failure
      }),
    ).resolves.toBeUndefined()

    expect(onError).toHaveBeenCalledTimes(1)
    expect(onError).toHaveBeenCalledWith(failure)
    expect(isBusy()).toBe(false)
  })

  it('passes a non-Error rejection through to onError unchanged', async () => {
    const { busy, setBusy, isBusy } = latch()
    const onError = vi.fn()

    await runGuarded({ busy, setBusy, onError }, () => Promise.reject('raw failure'))

    expect(onError).toHaveBeenCalledWith('raw failure')
    expect(isBusy()).toBe(false)
  })

  it('releases busy and routes a synchronous throw to onError', async () => {
    const { busy, setBusy, isBusy } = latch()
    const onError = vi.fn()
    const failure = new Error('sync boom')

    await runGuarded({ busy, setBusy, onError }, () => {
      throw failure
    })

    expect(onError).toHaveBeenCalledWith(failure)
    expect(isBusy()).toBe(false)
  })
})
