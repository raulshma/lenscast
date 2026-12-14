import { hashRouter, isNextRoute, type Route } from './router'

// The next UI's gallery is a route (#/media), not an overlay like classic's:
// closing it must land back on the screen it was opened from, or the key
// that toggles it (G, and Escape from the Media view) would drop a user who
// came from Logs or System onto Live. The origin is remembered on every open,
// so a stale entry can never outlive the visit that set it; a deep link has
// no origin and closes to Live.

let origin: Route | null = null

/** Remember where the gallery was opened from, so closing it lands back there. */
export function rememberGalleryOrigin(route: Route): void {
  // Only the screen (and its sub-tab shape) is kept — a media route's
  // mediaId belongs to a deep-linked viewer, not to a place to return to.
  // A legacy route the next shell has not redirected yet closes to Live,
  // which is where that redirect would have landed anyway.
  origin = isNextRoute(route.name) ? { name: route.name, tab: route.tab } : { name: 'live' }
}

/** Leave the Media view for the screen it was opened from (Live when unknown). */
export function closeGalleryRoute(): void {
  const destination = origin ?? { name: 'live' }
  origin = null
  hashRouter().navigate(destination)
}

/** Forget the remembered origin — tests only, so one case cannot steer the next. */
export function resetGalleryOriginForTests(): void {
  origin = null
}
