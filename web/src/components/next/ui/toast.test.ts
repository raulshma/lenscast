import { describe, expect, it, beforeEach, afterEach, vi } from 'vitest'
import { createRoot, createSignal } from 'solid-js'
import { pushToast, dismissToast, clearToasts, toastList, toastFailures } from './toast'

describe('toast store', () => {
  beforeEach(() => {
    vi.useFakeTimers()
    clearToasts()
  })

  afterEach(() => {
    vi.useRealTimers()
  })

  it('pushes toasts oldest-first', () => {
    pushToast('info', 'one')
    pushToast('danger', 'two')
    const list = toastList()
    expect(list.map((t) => t.message)).toEqual(['one', 'two'])
    expect(list[1].tone).toBe('danger')
  })

  it('ignores empty messages', () => {
    pushToast('info', '')
    expect(toastList()).toEqual([])
  })

  it('auto-dismisses after the timeout', () => {
    pushToast('success', 'bye', 1000)
    expect(toastList()).toHaveLength(1)
    vi.advanceTimersByTime(1001)
    expect(toastList()[0].exiting).toBe(true)
    vi.advanceTimersByTime(190)
    expect(toastList()).toHaveLength(0)
  })

  it('caps the stack so an error storm cannot pile up', () => {
    for (let i = 0; i < 8; i++) pushToast('warning', `m${i}`)
    const list = toastList()
    expect(list).toHaveLength(4)
    expect(list[0].message).toBe('m4')
    expect(list[3].message).toBe('m7')
  })

  it('dismisses by id through the exit window', () => {
    pushToast('info', 'a')
    const id = toastList()[0].id
    dismissToast(id)
    // The exit holds the toast in place (layout does not collapse)…
    expect(toastList()).toHaveLength(1)
    expect(toastList()[0].exiting).toBe(true)
    // …then the timer removes it once the window has elapsed.
    vi.advanceTimersByTime(190)
    expect(toastList()).toHaveLength(0)
  })

  it('never double-schedules an exiting toast', () => {
    pushToast('info', 'a')
    const id = toastList()[0].id
    dismissToast(id)
    const scheduled = vi.getTimerCount()
    dismissToast(id)
    expect(vi.getTimerCount()).toBe(scheduled)
    vi.advanceTimersByTime(190)
    expect(toastList()).toHaveLength(0)
  })
})

// What the shells hand their failure reports to (the console's and the
// viewer shell's own suites pin the wiring): an effect over the report.
describe('toastFailures', () => {
  beforeEach(() => {
    vi.useFakeTimers()
    clearToasts()
  })

  afterEach(() => {
    vi.useRealTimers()
  })

  it('toasts each report as it arrives — nothing for no report', () => {
    const [report, setReport] = createSignal<{ message: string } | null>(null)
    const dispose = createRoot((dispose) => {
      toastFailures(report)
      return dispose
    })
    expect(toastList()).toEqual([])
    setReport({ message: 'The device refused.' })
    expect(toastList().map((toast) => [toast.tone, toast.message])).toEqual([['danger', 'The device refused.']])
    // The report is the event, not its words: the same failure twice is two.
    setReport({ message: 'The device refused.' })
    expect(toastList()).toHaveLength(2)
    setReport(null)
    expect(toastList()).toHaveLength(2)
    // The effect belongs to the owner it was created under.
    dispose()
    setReport({ message: 'After the shell is gone.' })
    expect(toastList()).toHaveLength(2)
  })
})
