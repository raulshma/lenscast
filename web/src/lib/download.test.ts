// @vitest-environment jsdom
import { afterEach, describe, expect, it, vi } from 'vitest'
import { downloadBlob, downloadCsv, downloadJson, downloadUrl, snapshotUrl } from './download'

/**
 * The download ladder in jsdom, following the InspectorConfigurator
 * precedent: URL.createObjectURL/revokeObjectURL stubbed globally,
 * anchor clicks captured via a prototype spy (jsdom would otherwise try
 * to navigate). The anchor's href/download/in-DOM state at click time is
 * what a real browser starts the download from.
 */

interface ClickCapture {
  href: string | null
  download: string
  inBody: boolean
}

function captureClicks() {
  const clicks: ClickCapture[] = []
  vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(function (this: HTMLAnchorElement) {
    clicks.push({
      href: this.getAttribute('href'),
      download: this.download,
      inBody: document.body.contains(this),
    })
  })
  return clicks
}

function stubObjectUrls(prefix = 'blob:fake') {
  const createObjectURL = vi.fn((_blob: Blob) => `${prefix}-${createObjectURL.mock.calls.length}`)
  const revokeObjectURL = vi.fn((_url: string) => {})
  vi.stubGlobal('URL', { createObjectURL, revokeObjectURL })
  return { createObjectURL, revokeObjectURL }
}

async function blobText(blob: Blob): Promise<string> {
  return new Promise((resolve, reject) => {
    const reader = new FileReader()
    reader.onload = () => resolve(String(reader.result))
    reader.onerror = () => reject(reader.error)
    reader.readAsText(blob)
  })
}

afterEach(() => {
  vi.restoreAllMocks()
  vi.unstubAllGlobals()
  document.body.innerHTML = ''
})

describe('downloadBlob', () => {
  it('clicks an in-body anchor with the object URL and file name, then revokes DEFERRED (setTimeout 0 policy)', async () => {
    const { createObjectURL, revokeObjectURL } = stubObjectUrls()
    const clicks = captureClicks()
    const blob = new Blob(['bytes'], { type: 'image/jpeg' })

    downloadBlob(blob, 'SNAP.jpg')

    expect(createObjectURL).toHaveBeenCalledWith(blob)
    expect(clicks).toEqual([{ href: 'blob:fake-1', download: 'SNAP.jpg', inBody: true }])
    // Deferred: not revoked synchronously after click() — a sync revoke
    // can cancel the download in some browsers.
    expect(revokeObjectURL).not.toHaveBeenCalled()
    // The anchor is removed from the body after the click.
    expect(document.querySelectorAll('a')).toHaveLength(0)

    await vi.waitFor(() => expect(revokeObjectURL).toHaveBeenCalledWith('blob:fake-1'))
  })

  it('honours injected primitives (the defer seam controls exactly when revoke runs)', () => {
    const clicks = captureClicks()
    const createObjectURL = vi.fn((_blob: Blob) => 'blob:injected')
    const revokeObjectURL = vi.fn((_url: string) => {})
    let deferred: (() => void) | null = null

    downloadBlob(new Blob(['x']), 'x.bin', {
      createObjectURL,
      revokeObjectURL,
      defer: (fn) => { deferred = fn },
    })

    expect(clicks).toEqual([{ href: 'blob:injected', download: 'x.bin', inBody: true }])
    expect(revokeObjectURL).not.toHaveBeenCalled()
    deferred!()
    expect(revokeObjectURL).toHaveBeenCalledWith('blob:injected')
  })
})

describe('downloadJson', () => {
  it('downloads pretty-printed application/json under the given name', async () => {
    const { createObjectURL } = stubObjectUrls('blob:json')
    const clicks = captureClicks()
    const data = { version: 1, nested: { ok: true } }

    downloadJson(data, 'lenscast-settings-test.json')

    expect(clicks[0].download).toBe('lenscast-settings-test.json')
    const blob = createObjectURL.mock.calls[0][0] as Blob
    expect(blob.type).toBe('application/json')
    expect(JSON.parse(await blobText(blob))).toEqual(data)
  })
})

describe('downloadCsv', () => {
  it('downloads text/csv under the given name, opening with the byte-order mark a spreadsheet needs', async () => {
    const { createObjectURL } = stubObjectUrls('blob:csv')
    const clicks = captureClicks()
    const csv = 'timestamp,action\r\n2026-12-13T14:05:09.000Z,login\r\n'

    downloadCsv(csv, 'lenscast-audit.csv')

    expect(clicks[0].download).toBe('lenscast-audit.csv')
    const blob = createObjectURL.mock.calls[0][0] as Blob
    expect(blob.type).toBe('text/csv;charset=utf-8')
    // As bytes: a text decoder eats the mark, which is the point of it.
    const bytes = new Uint8Array(await blob.arrayBuffer())
    expect([...bytes.slice(0, 3)]).toEqual([0xef, 0xbb, 0xbf])
    expect(new TextDecoder().decode(bytes.subarray(3))).toBe(csv)
  })
})

describe('downloadUrl', () => {
  it('clicks an in-body anchor for the URL with the given file name and creates no object URL', () => {
    const { createObjectURL, revokeObjectURL } = stubObjectUrls()
    const clicks = captureClicks()

    downloadUrl('/snapshot?highres=1&save=1')
    downloadUrl('/api/media/clip-1/download', 'clip-1.mp4')

    expect(clicks).toEqual([
      { href: '/snapshot?highres=1&save=1', download: '', inBody: true },
      { href: '/api/media/clip-1/download', download: 'clip-1.mp4', inBody: true },
    ])
    expect(createObjectURL).not.toHaveBeenCalled()
    expect(revokeObjectURL).not.toHaveBeenCalled()
    expect(document.querySelectorAll('a')).toHaveLength(0)
  })

  it('supports the gallery batch loop: one anchor click per item, in order', () => {
    const clicks = captureClicks()
    const items = [
      { downloadUrl: '/dl/a.jpg', fileName: 'a.jpg' },
      { downloadUrl: '/dl/b.jpg', fileName: 'b.jpg' },
    ]

    for (const item of items) downloadUrl(item.downloadUrl, item.fileName)

    expect(clicks.map((c) => c.download)).toEqual(['a.jpg', 'b.jpg'])
    expect(document.querySelectorAll('a')).toHaveLength(0)
  })
})

describe('snapshotUrl', () => {
  it('is the high-res route, with the gallery save as the opt-in', () => {
    expect(snapshotUrl(false)).toBe('/snapshot?highres=1')
    expect(snapshotUrl(true)).toBe('/snapshot?highres=1&save=1')
  })
})
