import { createEffect, untrack, type Accessor, type Setter } from 'solid-js'
import { formatHash, hashRouter, type HashRouter, type RouteName } from '../lib/router'
import { closeMedia, openMedia, viewerTarget } from '../lib/viewerStore'

export interface HashRouteSyncDeps {
  showGallery: Accessor<boolean>
  setShowGallery: Setter<boolean>
  activeTab: Accessor<'camera' | 'app'>
  setActiveTab: Setter<'camera' | 'app'>
  /** The router to sync against; defaults to the app-wide browser singleton. */
  router?: HashRouter
}

/** What the sync last agreed on: the canonical hash plus the state it implies. */
interface SyncSnapshot {
  routeHash: string
  name: RouteName
  mediaId?: string
  open: boolean
  tab: 'camera' | 'app'
}

/**
 * The bidirectional hash-router ↔ tab/gallery sync extracted from
 * useAppState, as ONE effect arbitrated by a prev snapshot. Called from the
 * composition root at the position the two effects it replaces always
 * occupied.
 *
 * Why one effect: the pair it replaces (hash→state tracking only the route,
 * state→hash tracking state+route) settled in one hop only while the
 * hash→state effect happened to flush first — and Solid re-subscribes an
 * effect at the tail of a signal's observer list on every run, so that
 * order rotated between runs. In the classic shell the result was an
 * occasional bounce; under a next/viewer shell it was fatal-adjacent: the
 * shell's own normalization effect (legacy hash → next route, one hop after
 * arrival) shares the route signal, so state→hash kept rewriting the
 * normalized route back to the legacy one (open gallery + #/media →
 * navigate #/gallery → normalize #/media → …) until the stack blew. The
 * prev snapshot removes the arbiter entirely: whichever side moved since
 * the last run is the source of truth for this run — route moved ⇒ hash
 * wins and state follows; only state moved ⇒ state wins and the hash is
 * rewritten. The shell's normalization hop is a route move, so it always
 * lands in the hash-wins branch and can never be fought back.
 *
 * The returned snapshot deliberately holds the values read BEFORE this
 * run's writes: state this run applies itself then reads back as a
 * state-only change next run, where the state→hash branch merely confirms
 * the hash the state came from (every branch checks for an actual
 * contradiction) and pushes nothing. Both sides changing between runs
 * (a toggle racing an external hash change) resolves hash-wins — the hash
 * is what bookmarks, back/forward and notifications carry.
 */
export function createHashRouteSync(deps: HashRouteSyncDeps): { router: HashRouter } {
  const router = deps.router ?? hashRouter()

  createEffect((prev?: SyncSnapshot) => {
    const route = router.route()
    const open = deps.showGallery()
    const tab = deps.activeTab()
    const snapshot: SyncSnapshot = {
      routeHash: formatHash(route),
      name: route.name,
      mediaId: route.mediaId,
      open,
      tab,
    }

    if (prev === undefined || snapshot.routeHash !== prev.routeHash) {
      // Hash → state (also the mount pass: a startup deep link is a hash
      // move from nothing). Media-viewer deep links: #/gallery/<id>
      // (classic) and #/media/<id> (next UI) both open the shared viewer,
      // and leaving either closes it — except across the gallery↔media hop
      // for the same id, which the shell normalization itself makes.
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
        if (!open) deps.setShowGallery(true)
      } else {
        if (open) deps.setShowGallery(false)
        if (route.name === 'settings' || route.name === 'events') {
          if (tab !== 'app') deps.setActiveTab('app')
          if (route.name === 'events') {
            queueMicrotask(() => {
              document.getElementById('event-feed-anchor')?.scrollIntoView({ behavior: 'smooth', block: 'start' })
            })
          }
        }
      }
    } else if (open !== prev.open || tab !== prev.tab) {
      // State → hash: user-driven tab/gallery changes rewrite the hash only
      // when it contradicts the state (the '#/' default is compatible with
      // either tab), so the pair settles in one hop instead of oscillating.
      if (open && route.name !== 'gallery') {
        router.navigate({ name: 'gallery' })
      } else if (!open && route.name === 'gallery') {
        router.navigate({ name: tab === 'app' ? 'settings' : 'dashboard' })
      } else if (!open && tab !== 'app' && (route.name === 'settings' || route.name === 'events')) {
        router.navigate({ name: 'dashboard' })
      }
    }
    return snapshot
  })

  return { router }
}
