// The default gallery's grid density (S/M/L): a display preference kept in
// this browser, in the uiMode/playerMode store shape — a pure parse, an
// injectable deps pair for tests, a lazy singleton, and storage failures
// that keep the in-session choice. The classic gallery has no density
// control and never reads this.

export const GALLERY_DENSITY_STORAGE_KEY = 'lenscast.galleryDensity'

export type GalleryDensity = 's' | 'm' | 'l'

/** The remembered density; anything but `s`/`l` reads as the default `m`. */
export function parseGalleryDensity(raw: string | null): GalleryDensity {
  return raw === 's' || raw === 'l' ? raw : 'm'
}

export interface GalleryDensityDeps {
  get(): string | null
  set(value: string): void
}

export function createGalleryDensityPrefs(deps: GalleryDensityDeps) {
  let current = parseGalleryDensity(deps.get())
  return {
    get: (): GalleryDensity => current,
    set(value: GalleryDensity) {
      current = value
      try {
        deps.set(value)
      } catch {
        // Storage failures (full, private mode) keep the choice for this session.
      }
    },
  }
}

function localStorageDeps(): GalleryDensityDeps {
  return {
    get: () => (typeof localStorage !== 'undefined' ? localStorage.getItem(GALLERY_DENSITY_STORAGE_KEY) : null),
    set: (value) => {
      if (typeof localStorage !== 'undefined') localStorage.setItem(GALLERY_DENSITY_STORAGE_KEY, value)
    },
  }
}

let singleton: ReturnType<typeof createGalleryDensityPrefs> | null = null

/** The app-wide store; created lazily so importing in node tests is safe. */
export function galleryDensityStore() {
  if (!singleton) singleton = createGalleryDensityPrefs(localStorageDeps())
  return singleton
}

/** Reset the module singleton between tests: the next call reads storage again. */
export function resetGalleryDensityStoreForTests(): void {
  singleton = null
}
