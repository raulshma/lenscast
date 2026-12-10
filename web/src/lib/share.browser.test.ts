// @vitest-environment jsdom
import { afterEach, describe, expect, it, vi } from 'vitest'
import { copyText } from './share'

/**
 * copyText's BROWSER defaults (no injected deps), in jsdom: the lazy
 * navigator.clipboard / document.execCommand resolution at call time.
 * (The injected-seam ordering lives in share.test.ts, node env.)
 * jsdom ships neither clipboard nor execCommand, so each test stubs
 * exactly the rungs it exercises — the plain-HTTP LAN shape is
 * "clipboard undefined + execCommand present".
 */

function stubClipboard(writeText: (t: string) => Promise<void>) {
  Object.defineProperty(navigator, 'clipboard', { value: { writeText }, configurable: true })
}

function stubExecCommand(execCommand: (cmd: string) => boolean) {
  Object.defineProperty(document, 'execCommand', { value: execCommand, configurable: true, writable: true })
}

afterEach(() => {
  vi.restoreAllMocks()
  delete (navigator as unknown as Record<string, unknown>).clipboard
  delete (document as unknown as Record<string, unknown>).execCommand
})

describe('copyText browser defaults', () => {
  it('prefers navigator.clipboard when present and never touches execCommand', async () => {
    const writeText = vi.fn(async (_t: string) => {})
    const execCommand = vi.fn((_cmd: string) => true)
    stubClipboard(writeText)
    stubExecCommand(execCommand)

    await expect(copyText('hello')).resolves.toBe(true)
    expect(writeText).toHaveBeenCalledWith('hello')
    expect(execCommand).not.toHaveBeenCalled()
  })

  it('falls back to execCommand when navigator.clipboard is undefined (plain-HTTP LAN origin)', async () => {
    const execCommand = vi.fn((_cmd: string) => true)
    stubExecCommand(execCommand)
    expect((navigator as unknown as Record<string, unknown>).clipboard).toBeUndefined()

    await expect(copyText('lan-copy')).resolves.toBe(true)
    expect(execCommand).toHaveBeenCalledWith('copy')
    // The scratch textarea is removed afterwards.
    expect(document.querySelectorAll('textarea')).toHaveLength(0)
  })

  it('falls back to execCommand when the Clipboard API rejects', async () => {
    const writeText = vi.fn(async (_t: string) => { throw new Error('denied') })
    const execCommand = vi.fn((_cmd: string) => true)
    stubClipboard(writeText)
    stubExecCommand(execCommand)

    await expect(copyText('x')).resolves.toBe(true)
    expect(execCommand).toHaveBeenCalledWith('copy')
  })

  it('reports failure when both rungs fail, and still cleans up the scratch element', async () => {
    const writeText = vi.fn(async (_t: string) => { throw new Error('denied') })
    stubClipboard(writeText)
    stubExecCommand(() => false)
    await expect(copyText('x')).resolves.toBe(false)
    expect(document.querySelectorAll('textarea')).toHaveLength(0)

    stubExecCommand(() => { throw new Error('no exec') })
    await expect(copyText('x')).resolves.toBe(false)
    expect(document.querySelectorAll('textarea')).toHaveLength(0)
  })

  it('reports failure when neither rung exists', async () => {
    await expect(copyText('x')).resolves.toBe(false)
  })

  it('an injected primitive overrides its browser default rung', async () => {
    // Injected execCopy=false wins over a working browser execCommand.
    const execCommand = vi.fn((_cmd: string) => true)
    stubExecCommand(execCommand)
    await expect(copyText('x', { execCopy: () => false })).resolves.toBe(false)
    expect(execCommand).not.toHaveBeenCalled()

    // Injected writeText is used instead of the browser clipboard.
    const writeText = vi.fn(async (_t: string) => {})
    const browserWriteText = vi.fn(async (_t: string) => {})
    stubClipboard(browserWriteText)
    await expect(copyText('y', { writeText })).resolves.toBe(true)
    expect(writeText).toHaveBeenCalledWith('y')
    expect(browserWriteText).not.toHaveBeenCalled()
  })

  it('a missing injected rung falls back to the other browser default', async () => {
    // writeText injected and rejecting, execCopy not injected → browser exec.
    const execCommand = vi.fn((_cmd: string) => true)
    stubExecCommand(execCommand)
    const writeText = vi.fn(async (_t: string) => { throw new Error('denied') })

    await expect(copyText('x', { writeText })).resolves.toBe(true)
    expect(execCommand).toHaveBeenCalledWith('copy')
  })
})
