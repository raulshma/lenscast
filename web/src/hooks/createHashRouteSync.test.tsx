// @vitest-environment jsdom
import { afterEach, describe, expect, it, vi } from 'vitest'
import { cleanup, render } from '@solidjs/testing-library'
import { createSignal } from 'solid-js'
import { createHashRouteSync } from './createHashRouteSync'
import { createHashRouter, formatHash, type Route } from '../lib/router'
import { closeMedia, viewerTarget } from '../lib/viewerStore'

/**
 * The hash-router ↔ tab/gallery sync against the real router factory over
 * in-memory hash primitives (the `createHashRouter` deps seam — no browser
 * singleton, no location.hash): a state→hash rewrite is observed as a
 * pushed hash, an external hashchange (back/forward, a typed link, a
 * notification click) is driven through the captured callback.
 *
 * Every test settles first: the mount effects flush once (as they do at
 * app startup, long before any user toggle or deep link), and only then
 * does the test move state or the hash.
 */

type Tab = 'camera' | 'app'

/** Let the mount effects run their first pass, the way app startup does. */
async function settle(): Promise<void> {
  await new Promise((r) => setTimeout(r, 0))
  await Promise.resolve()
}

function mount(initial: { route?: Route; tab?: Tab; gallery?: boolean } = {}) {
  let hash = formatHash(initial.route ?? { name: 'dashboard' })
  let externalChange: (() => void) | null = null
  const pushed: string[] = []

  let api!: {
    router: ReturnType<typeof createHashRouter>
    showGallery: () => boolean
    setShowGallery: (v: boolean) => void
    activeTab: () => Tab
    setActiveTab: (v: Tab) => void
  }
  const view = render(() => {
    const router = createHashRouter({
      getHash: () => hash,
      pushHash: (h) => {
        pushed.push(h)
        hash = h
      },
      onHashChange: (cb) => {
        externalChange = cb
        return () => {}
      },
    })
    const [showGallery, setShowGallery] = createSignal(initial.gallery ?? false)
    const [activeTab, setActiveTab] = createSignal<Tab>(initial.tab ?? 'camera')
    createHashRouteSync({ showGallery, setShowGallery, activeTab, setActiveTab, router })
    api = { router, showGallery, setShowGallery, activeTab, setActiveTab }
    return <div data-testid="hash-sync" />
  })

  return {
    view,
    pushed,
    settle,
    route: () => api.router.route(),
    showGallery: () => api.showGallery(),
    setShowGallery: (v: boolean) => api.setShowGallery(v),
    activeTab: () => api.activeTab(),
    setActiveTab: (v: Tab) => api.setActiveTab(v),
    /** An external hash change: back/forward, a typed link, a notification. */
    pushRoute: (r: Route) => {
      hash = formatHash(r)
      externalChange?.()
    },
  }
}

afterEach(() => {
  cleanup()
  closeMedia()
  vi.restoreAllMocks()
})

describe('createHashRouteSync state → hash', () => {
  it('tab→gallery: opening the gallery rewrites the hash once and settles (no loop back)', async () => {
    const h = mount()
    await h.settle()
    expect(h.pushed).toEqual([])

    h.setShowGallery(true)
    await vi.waitFor(() => expect(h.pushed).toEqual(['#/gallery']))
    await vi.waitFor(() => expect(h.route()).toEqual({ name: 'gallery' }))
    await h.settle()
    // The hash→state effect sees gallery + open and does nothing: one hop.
    expect(h.pushed).toEqual(['#/gallery'])
    expect(h.showGallery()).toBe(true)
  })

  it('gallery→tab restore (camera tab): closing the gallery returns to the dashboard hash', async () => {
    const h = mount({ route: { name: 'gallery' }, tab: 'camera' })
    await h.settle()
    // hash → state at mount: the gallery route opens the gallery locally,
    // and state→hash agrees, so nothing is pushed.
    expect(h.showGallery()).toBe(true)
    expect(h.pushed).toEqual([])

    h.setShowGallery(false)
    await vi.waitFor(() => expect(h.pushed).toEqual(['#/']))
    await vi.waitFor(() => expect(h.route()).toEqual({ name: 'dashboard' }))
    await h.settle()
    expect(h.pushed).toEqual(['#/'])
  })

  it('gallery→tab restore (app tab): closing the gallery returns to the settings hash', async () => {
    const h = mount({ route: { name: 'gallery' }, tab: 'app' })
    await h.settle()
    expect(h.showGallery()).toBe(true)
    expect(h.pushed).toEqual([])

    h.setShowGallery(false)
    await vi.waitFor(() => expect(h.pushed).toEqual(['#/settings']))
    await vi.waitFor(() => expect(h.route()).toEqual({ name: 'settings' }))
    await h.settle()
    expect(h.pushed).toEqual(['#/settings'])
  })

  it('the dashboard default is compatible with either tab: matching state never pushes a hash', async () => {
    const camera = mount()
    await camera.settle()
    expect(camera.pushed).toEqual([])

    cleanup()
    const app = mount({ tab: 'app' })
    await app.settle()
    expect(app.pushed).toEqual([])
  })
})

describe('createHashRouteSync hash → state', () => {
  it('a gallery deep link opens the gallery; leaving it closes the gallery — no hash pushed back', async () => {
    const h = mount()
    await h.settle()

    h.pushRoute({ name: 'gallery' })
    await vi.waitFor(() => expect(h.showGallery()).toBe(true))
    await h.settle()
    expect(h.pushed).toEqual([])

    h.pushRoute({ name: 'dashboard' })
    await vi.waitFor(() => expect(h.showGallery()).toBe(false))
    await h.settle()
    expect(h.pushed).toEqual([])
  })

  it('settings/events routes land on the app tab and settle without pushing a hash back', async () => {
    const h = mount()
    await h.settle()

    h.pushRoute({ name: 'settings' })
    await vi.waitFor(() => expect(h.activeTab()).toBe('app'))
    await h.settle()
    // hash→state flips the tab; state→hash then agrees (app tab + settings
    // route) and never rewrites the hash.
    expect(h.pushed).toEqual([])
    expect(h.route()).toEqual({ name: 'settings' })
  })

  it('the state→hash guard: holding the camera tab against a settings route rewrites the hash to the dashboard once', async () => {
    const h = mount({ route: { name: 'settings' }, tab: 'app' })
    await h.settle()
    expect(h.pushed).toEqual([])

    h.setActiveTab('camera')
    await vi.waitFor(() => expect(h.pushed).toEqual(['#/']))
    await vi.waitFor(() => expect(h.route()).toEqual({ name: 'dashboard' }))
    await h.settle()
    expect(h.pushed).toEqual(['#/'])
  })
})

describe('createHashRouteSync media-viewer prev-tracking', () => {
  it('opens the viewer on a media deep link, keeps it across gallery↔media for the same id, and closes it on leaving', async () => {
    const h = mount()
    await h.settle()

    h.pushRoute({ name: 'gallery', mediaId: 'clip-1' })
    await vi.waitFor(() => expect(viewerTarget()?.id).toBe('clip-1'))

    // Same media under the other route name: the prev-tracking verdict
    // (stillSameMedia) keeps the viewer open.
    h.pushRoute({ name: 'media', mediaId: 'clip-1' })
    await h.settle()
    expect(viewerTarget()?.id).toBe('clip-1')

    h.pushRoute({ name: 'dashboard' })
    await vi.waitFor(() => expect(viewerTarget()).toBeNull())

    h.pushRoute({ name: 'media', mediaId: 'clip-2' })
    await vi.waitFor(() => expect(viewerTarget()?.id).toBe('clip-2'))
  })
})
