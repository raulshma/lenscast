// The gallery's two skins (the classic Gallery overlay and the next Media
// view) render one search box id and share one focus rule (issue #41): '/'
// opens the gallery and lands in the box, while G only browses — so a second
// G stays a shortcut instead of a typed character. A lightbox round trip
// while a search is under way hands the box back on the way out.

/** The search box both gallery skins render. */
export const GALLERY_SEARCH_INPUT_ID = 'gallery-search-input'

/** Focus the gallery's search box wherever it is on screen; a no-op when none is. */
export function focusGallerySearch(): void {
  const input = document.getElementById(GALLERY_SEARCH_INPUT_ID) as HTMLInputElement | null
  input?.focus()
}

/**
 * The lightbox just closed over the gallery: a search in progress gets the
 * box back so the next query can be typed right away. An empty box stays out
 * of the way — the viewer's own focus return (the tile that opened it)
 * stands, which is what keeps G a toggle rather than a keystroke in the box.
 */
export function restoreGallerySearchFocus(searchInput: string): void {
  if (!searchInput.trim()) return
  // One microtask lands after the close's own focus restore, which runs in
  // the same update — this call is then the last word.
  queueMicrotask(focusGallerySearch)
}
