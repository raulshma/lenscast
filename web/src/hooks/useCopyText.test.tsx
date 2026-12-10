// @vitest-environment jsdom
import { afterEach, describe, expect, it, vi } from 'vitest'
import { cleanup, render } from '@solidjs/testing-library'
import { useCopyText, type UseCopyText } from './useCopyText'

/**
 * The shared copy-button hook: copyText through the browser ladder, plus
 * a flashLater-backed "copied" flash that fires ONLY on success. The
 * keyed slot is StreamPreview's web/rtsp row semantics (one slot, two
 * keys); the default key is the boolean buttons' flash.
 */

type CopyHook = UseCopyText

function mountCopy(options: Parameters<typeof useCopyText>[0] = {}) {
  let hook!: CopyHook
  const view = render(() => {
    hook = useCopyText(options)
    return <div data-testid="copy-box" />
  })
  return { hook: () => hook, view }
}

function stubClipboard(writeText: (t: string) => Promise<void>) {
  Object.defineProperty(navigator, 'clipboard', { value: { writeText }, configurable: true })
}

function stubExecCommand(execCommand: (cmd: string) => boolean) {
  Object.defineProperty(document, 'execCommand', { value: execCommand, configurable: true, writable: true })
}

afterEach(() => {
  cleanup()
  vi.restoreAllMocks()
  vi.useRealTimers()
  delete (navigator as unknown as Record<string, unknown>).clipboard
  delete (document as unknown as Record<string, unknown>).execCommand
})

describe('useCopyText', () => {
  it('flashes copied on success and clears it after the configured ms', async () => {
    vi.useFakeTimers()
    stubClipboard(vi.fn(async (_t: string) => {}))
    const { hook } = mountCopy({ ms: 2000 })

    await expect(hook().copy('hello')).resolves.toBe(true)
    expect(hook().copied()).toBe(true)
    expect(hook().value()).toBe('copied')

    vi.advanceTimersByTime(1999)
    expect(hook().copied()).toBe(true)
    vi.advanceTimersByTime(1)
    expect(hook().copied()).toBe(false)
    expect(hook().value()).toBe('')
  })

  it('does not flash on failure — neither when the clipboard rejects nor when exec fails', async () => {
    vi.useFakeTimers()
    stubClipboard(vi.fn(async (_t: string) => { throw new Error('denied') }))
    const { hook } = mountCopy()
    expect((document as unknown as Record<string, unknown>).execCommand).toBeUndefined()

    await expect(hook().copy('x')).resolves.toBe(false)
    expect(hook().copied()).toBe(false)
    expect(hook().value()).toBe('')

    stubExecCommand(() => false)
    await expect(hook().copy('x')).resolves.toBe(false)
    expect(hook().copied()).toBe(false)
  })

  it('copies via the exec fallback on a clipboard-less (plain-HTTP) origin and flashes', async () => {
    stubExecCommand(() => true)
    const { hook } = mountCopy()

    await expect(hook().copy('lan')).resolves.toBe(true)
    expect(hook().copied()).toBe(true)
  })

  it('keys the flash slot: a newer key replaces the older, shared with one slot', async () => {
    vi.useFakeTimers()
    stubClipboard(vi.fn(async (_t: string) => {}))
    const { hook } = mountCopy({ ms: 2000 })

    await hook().copy('web-url', 'web')
    expect(hook().value()).toBe('web')

    await hook().copy('rtsp-url', 'rtsp')
    expect(hook().value()).toBe('rtsp')
    expect(hook().copied()).toBe(true)

    // The older flash's timer must not wipe the newer flash.
    vi.advanceTimersByTime(2000 - 1)
    expect(hook().value()).toBe('rtsp')
    vi.advanceTimersByTime(1)
    expect(hook().value()).toBe('')
  })

  it('resolves a getter argument at copy time', async () => {
    const writeText = vi.fn(async (_t: string) => {})
    stubClipboard(writeText)
    const { hook } = mountCopy()
    let text = 'first'

    await hook().copy(() => text)
    text = 'second'
    await hook().copy(() => text)

    expect(writeText.mock.calls.map((c) => c[0])).toEqual(['first', 'second'])
  })
})
