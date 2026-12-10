import { createEffect, untrack, type Accessor, type Setter } from 'solid-js'
import { hashRouter, type HashRouter, type RouteName } from '../lib/router'
import { closeMedia, openMedia, viewerTarget } from '../lib/viewerStore'

export interface HashRouteSyncDeps {
  showGallery: Accessor<boolean>
  setShowGallery: Setter<boolean>
  activeTab: Accessor<'camera' | 'app'>
  setActiveTab: Setter<'camera' | 'app'>
  /** The router to sync against; defaults to the app-wide browser singleton. */
  router?: HashRouter
}

/**
 * The bidirectional hash-router ↔ tab/gallery sync extracted from
 * useAppState: hash → state (deep links, back/forward, notification clicks)
 * and state → hash (only when the hash contradicts the state, so the pair
 * settles in one hop). Called from the composition root at the position the
 * two effects always occupied, so their creation order is unchanged.
 */
export function createHashRouteSync(deps: HashRouteSyncDeps): { router: HashRouter } {
  const router = deps.router ?? hashRouter()
  // Subscription discipline (the pair's settle depends on it): this effect
  // tracks ONLY the route. Its reads of the state side (gallery/tab and the
  // viewer target) are untracked — tracking them made the effect order the
  // arbiter: a gallery toggle landed in observer order, so hash→state could
  // close the gallery before state→hash ever rewrote the hash (and a deep
  // link could bounce the other way after a re-subscription flipped the
  // order). Untracked, a route change is the one trigger here, and the
  // state→hash effect below owns every state-side change.
  createEffect((prev?: { name: RouteName; mediaId?: string }) => {
    const route = router.route()
    // Media-viewer deep links: #/gallery/<id> (classic) and #/media/<id>
    // (next UI) both open the shared viewer, and leaving either closes it.
    const prevOnMedia = prev?.mediaId != null && (prev.name === 'gallery' || prev.name === 'media')
    const stillSameMedia = route.mediaId != null && route.mediaId === prev?.mediaId &&
      (route.name === 'gallery' || route.name === 'media')
    if (prevOnMedia && !stillSameMedia) {
      closeMedia()
    }
    if ((route.name === 'gallery' || route.name === 'media') && route.mediaId &&
        untrack(() => viewerTarget()?.id) !== route.mediaId) {
      openMedia(route.mediaId)
    }
    if (route.name === 'gallery') {
      if (!untrack(() => deps.showGallery())) deps.setShowGallery(true)
    } else {
      if (untrack(() => deps.showGallery())) deps.setShowGallery(false)
      if (route.name === 'settings' || route.name === 'events') {
        if (untrack(() => deps.activeTab()) !== 'app') deps.setActiveTab('app')
        if (route.name === 'events') {
          queueMicrotask(() => {
            document.getElementById('event-feed-anchor')?.scrollIntoView({ behavior: 'smooth', block: 'start' })
          })
        }
      }
    }
    return { name: route.name, mediaId: route.mediaId }
  })

  // state → hash: user-driven tab/gallery changes rewrite the hash only when
  // it contradicts the state (the '#/' default is compatible with either
  // tab), so the pair settles in one hop instead of oscillating.
  createEffect(() => {
    const open = deps.showGallery()
    const tab = deps.activeTab()
    const route = router.route()
    if (open && route.name !== 'gallery') {
      router.navigate({ name: 'gallery' })
    } else if (!open && route.name === 'gallery') {
      router.navigate({ name: tab === 'app' ? 'settings' : 'dashboard' })
    } else if (!open && tab !== 'app' && (route.name === 'settings' || route.name === 'events')) {
      router.navigate({ name: 'dashboard' })
    }
  })

  return { router }
}
