import { createMemo, createResource, type Accessor } from 'solid-js'
import * as api from '../api/client'
import {
  FORECAST_PAGE_SIZE,
  forecastStorage,
  type CaptureEdges,
  type StorageForecast,
} from '../lib/storageForecast'

/**
 * The storage card's forecast.read behavior, one factory consumed by two
 * thin skins: the classic `components/StorageCard.tsx` and the next kit
 * panel `components/next/views/live/StoragePanel.tsx` (the useGalleryPager
 * precedent: the factory owns the two resource fetches and the memo; the
 * skins keep only markup, plus the shared pure clamps from
 * `lib/storageForecast`).
 *
 * The twins' fetch/forecast code was byte-identical, so there was no
 * divergence to resolve: the newest capture edge comes from gallery
 * page 0, the oldest from the last page when one exists, and the memo
 * hides the estimate (null) on any fetch failure, an empty gallery,
 * under two days of history, or zero usage — a made-up estimate is worse
 * than none.
 */

/**
 * The oldest and newest retained capture timestamps, from the gallery's
 * newest-first pages: page 0 carries the newest edge; when more pages
 * exist the last page carries the oldest. An empty first page (or an
 * empty last page, falling back to page 0's span) follows the twins
 * verbatim.
 */
export async function fetchCaptureEdges(
  getGalleryApi: typeof api.getGallery = api.getGallery,
  pageSize: number = FORECAST_PAGE_SIZE,
): Promise<CaptureEdges> {
  // Newest edge from page 0; the oldest needs the last page when one exists.
  const first = await getGalleryApi(undefined, 0, pageSize)
  const stamps = first.items.map((i) => i.timestamp)
  if (stamps.length === 0) return { oldestMs: null, newestMs: null }
  const newestMs = Math.max(...stamps)
  if (!first.hasMore) return { oldestMs: Math.min(...stamps), newestMs }
  const lastPage = Math.max(0, Math.floor((first.total - 1) / pageSize))
  const last = lastPage === 0 ? first : await getGalleryApi(undefined, lastPage, pageSize)
  const lastStamps = last.items.map((i) => i.timestamp)
  return lastStamps.length === 0
    ? { oldestMs: Math.min(...stamps), newestMs }
    : { oldestMs: Math.min(...lastStamps), newestMs }
}

export interface StorageForecastDeps {
  /** Fetch seams — production defaults are the api client; tests inject fakes. */
  getGallery?: typeof api.getGallery
  getSystemInfo?: typeof api.getSystemInfo
  pageSize?: number
}

export interface StorageForecastController {
  /** The days-until-quota estimate; null hides the line (see module doc). */
  forecast: Accessor<StorageForecast | null>
}

export function createStorageForecast(deps: StorageForecastDeps = {}): StorageForecastController {
  const getGalleryApi = deps.getGallery ?? api.getGallery
  const getSystemInfoApi = deps.getSystemInfo ?? api.getSystemInfo
  const pageSize = deps.pageSize ?? FORECAST_PAGE_SIZE

  const [system] = createResource(() => getSystemInfoApi())
  const [edges] = createResource(() => fetchCaptureEdges(getGalleryApi, pageSize))

  // Null (any fetch failure, empty gallery, <2 days of history, zero usage)
  // simply hides the line — a made-up estimate is worse than none. The
  // resources' own `.error` accessors (the StatsPanel pattern) are
  // consulted before the data accessors: a failed read throws out of
  // the accessor itself, so the twins comment ("any fetch failure hides
  // the line") needs this guard to hold.
  const forecast = createMemo<StorageForecast | null>(() => {
    if (system.error || edges.error) return null
    const sys = system()
    const cap = edges()
    if (!sys || !cap || cap.oldestMs === null || cap.newestMs === null) return null
    return forecastStorage({
      oldestCaptureMs: cap.oldestMs,
      newestCaptureMs: cap.newestMs,
      usedBytes: sys.storage.usedBytes,
      quotaBytes: sys.storage.quotaBytes,
    })
  })

  return { forecast }
}
