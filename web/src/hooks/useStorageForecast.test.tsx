// @vitest-environment jsdom
import { afterEach, describe, expect, it, vi } from 'vitest'
import { cleanup, render } from '@solidjs/testing-library'
import type { GalleryItem, GalleryResponse, SystemInfo } from '../types'
import {
  createStorageForecast,
  fetchCaptureEdges,
  type StorageForecastController,
  type StorageForecastDeps,
} from './useStorageForecast'

/**
 * The shared storage-forecast behavior (the useGalleryPager factory
 * pattern) against injected API seams: the capture-edge probes (newest
 * from page 0, oldest from the last page) and the memo that hides the
 * estimate whenever the data cannot support one.
 */

const DAY = 86_400_000
const GB = 1024 ** 3
const NEWEST = Date.parse('2026-09-09T12:00:00Z')

function makeItem(id: string, timestamp: number): GalleryItem {
  return {
    id,
    type: 'PHOTO',
    fileName: `${id}.jpg`,
    timestamp,
    fileSizeBytes: 1024,
    durationMs: 0,
    favorite: false,
    thumbnailUrl: `/thumb/${id}`,
    url: `/media/${id}`,
    downloadUrl: `/download/${id}`,
  }
}

function page(items: GalleryItem[], total: number, hasMore: boolean, pageNum = 0): GalleryResponse {
  return { items, total, page: pageNum, pageSize: 50, hasMore }
}

function systemInfo(usedBytes: number, quotaBytes: number): SystemInfo {
  return {
    storage: { usedBytes, quotaBytes, freeBytes: quotaBytes - usedBytes, totalBytes: quotaBytes },
  } as unknown as SystemInfo
}

afterEach(() => {
  cleanup()
  vi.restoreAllMocks()
})

describe('fetchCaptureEdges', () => {
  it('single page: oldest and newest both come from page 0, one fetch only', async () => {
    const getGallery = vi.fn(async () =>
      page([makeItem('new', NEWEST), makeItem('old', NEWEST - 6 * DAY)], 2, false),
    )
    const edges = await fetchCaptureEdges(getGallery)
    expect(getGallery).toHaveBeenCalledTimes(1)
    expect(getGallery).toHaveBeenCalledWith(undefined, 0, 50)
    expect(edges).toEqual({ oldestMs: NEWEST - 6 * DAY, newestMs: NEWEST })
  })

  it('multi page: the oldest edge comes from the last page', async () => {
    const getGallery = vi.fn(async (_type?: string, pageNum = 0, _pageSize = 0) =>
      pageNum === 0
        ? page([makeItem('a', NEWEST)], 101, true, 0)
        : page([makeItem('z', NEWEST - 20 * DAY)], 101, false, 2),
    )
    const edges = await fetchCaptureEdges(getGallery)
    // total 101 at pageSize 50 → last page index 2.
    expect(getGallery.mock.calls.map((c) => [c[1], c[2]])).toEqual([[0, 50], [2, 50]])
    expect(edges).toEqual({ oldestMs: NEWEST - 20 * DAY, newestMs: NEWEST })
  })

  it('empty gallery: both edges null after the first probe', async () => {
    const getGallery = vi.fn(async () => page([], 0, false))
    expect(await fetchCaptureEdges(getGallery)).toEqual({ oldestMs: null, newestMs: null })
    expect(getGallery).toHaveBeenCalledTimes(1)
  })

  it('empty last page falls back to page 0 span (the twins fallback)', async () => {
    const getGallery = vi.fn(async (_type?: string, pageNum = 0) =>
      pageNum === 0
        ? page([makeItem('a', NEWEST), makeItem('b', NEWEST - 3 * DAY)], 51, true, 0)
        : page([], 51, false, 1),
    )
    expect(await fetchCaptureEdges(getGallery)).toEqual({ oldestMs: NEWEST - 3 * DAY, newestMs: NEWEST })
  })

  it('honours an injected page size for the last-page computation', async () => {
    const getGallery = vi.fn(async (_type?: string, pageNum = 0, _pageSize = 0) =>
      pageNum === 0
        ? page([makeItem('a', NEWEST)], 21, true, 0)
        : page([makeItem('z', NEWEST - 9 * DAY)], 21, false, 2),
    )
    const edges = await fetchCaptureEdges(getGallery, 10)
    expect(getGallery.mock.calls.map((c) => [c[1], c[2]])).toEqual([[0, 10], [2, 10]])
    expect(edges.oldestMs).toBe(NEWEST - 9 * DAY)
  })
})

/** Lets the (already-resolved fake) resource fetches settle into the memo. */
async function flushForecast() {
  for (let i = 0; i < 3; i++) await new Promise((r) => setTimeout(r, 0))
}

function mountForecast(deps: StorageForecastDeps) {
  let ctl!: StorageForecastController
  const view = render(() => {
    ctl = createStorageForecast(deps)
    return <div data-testid="storage-forecast" />
  })
  return { ctl: () => ctl, view }
}

describe('createStorageForecast', () => {
  it('derives the forecast from the system storage over the capture span', async () => {
    const getGallery = vi.fn(async () =>
      page([makeItem('new', NEWEST), makeItem('old', NEWEST - 14 * DAY)], 2, false),
    )
    const getSystemInfo = vi.fn(async () => systemInfo(2 * GB, 10 * GB))
    const { ctl } = mountForecast({ getGallery, getSystemInfo })

    await vi.waitFor(() => expect(ctl().forecast()).not.toBeNull())
    // The edges themselves are pinned by the fetchCaptureEdges cases above;
    // here the live surface is only the derived forecast over that span.
    expect(ctl().forecast()!.daysRemaining).toBe(56)
    expect(ctl().forecast()!.daysSpanned).toBeCloseTo(14)
  })

  it('hides the forecast (null) on an empty gallery', async () => {
    const getGallery = vi.fn(async () => page([], 0, false))
    const getSystemInfo = vi.fn(async () => systemInfo(2 * GB, 10 * GB))
    const { ctl } = mountForecast({ getGallery, getSystemInfo })

    await vi.waitFor(() => expect(getGallery).toHaveBeenCalled())
    await flushForecast()
    expect(ctl().forecast()).toBeNull()
  })

  it('hides the forecast when a fetch fails instead of throwing', async () => {
    const getGallery = vi.fn(async () => { throw new Error('gallery down') })
    const getSystemInfo = vi.fn(async () => systemInfo(2 * GB, 10 * GB))
    const { ctl } = mountForecast({ getGallery, getSystemInfo })

    await vi.waitFor(() => expect(getSystemInfo).toHaveBeenCalled())
    // Give the rejected gallery resource its ticks, then assert the memo stays null.
    await flushForecast()
    expect(ctl().forecast()).toBeNull()
  })

  it('hides the forecast for under two days of capture history', async () => {
    const getGallery = vi.fn(async () =>
      page([makeItem('new', NEWEST), makeItem('old', NEWEST - DAY)], 2, false),
    )
    const getSystemInfo = vi.fn(async () => systemInfo(2 * GB, 10 * GB))
    const { ctl } = mountForecast({ getGallery, getSystemInfo })

    await vi.waitFor(() => expect(getGallery).toHaveBeenCalled())
    await flushForecast()
    expect(ctl().forecast()).toBeNull()
  })
})
