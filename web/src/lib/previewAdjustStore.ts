import { createSignal } from 'solid-js'
import {
  clampGamma,
  clampVolume,
  GAMMA_NEUTRAL,
  parsePreviewAdjust,
  serializePreviewAdjust,
  stepGamma,
  stepVolume,
  toggledMute,
} from './previewAdjust'

// The preview adjustment (issue #45) — a persisted client preference in the
// uiMode / streamStatsOverlay shape: a pure parse of what storage holds, a
// lazy localStorage singleton, and a storage failure that keeps the change
// for the session. These are VIEW preferences of this browser (the picture
// it renders and the gain it plays), never device settings: nothing here
// writes to the camera, so every adjustment is a local signal write plus
// one storage write, and the remembered player-mode precedent applies —
// only the operator's/viewer's own adjustments are remembered, and a
// stored value is always re-clamped on the way back in.

export const PREVIEW_ADJUST_STORAGE_KEY = 'lenscast.previewAdjust'

export interface PreviewAdjustStoreDeps {
  get(): string | null
  set(value: string): void
}

export function createPreviewAdjustStore(deps: PreviewAdjustStoreDeps) {
  const initial = parsePreviewAdjust(deps.get())
  const [gamma, setGammaSignal] = createSignal(initial.gamma)
  const [volume, setVolumeSignal] = createSignal(initial.volume)
  const [lastVolume, setLastVolumeSignal] = createSignal(initial.lastVolume)

  function persist(nextGamma: number, nextVolume: number, nextLast: number) {
    setGammaSignal(nextGamma)
    setVolumeSignal(nextVolume)
    setLastVolumeSignal(nextLast)
    try {
      deps.set(serializePreviewAdjust({ gamma: nextGamma, volume: nextVolume, lastVolume: nextLast }))
    } catch {
      // Storage failures (full, private mode) keep the adjustment for this session.
    }
  }

  const store = {
    /** The gamma in force (1 = neutral, no filter). */
    gamma,
    /** The playback volume in force, 0..1 — 0 IS muted (the toggle remembers separately). */
    volume,
    /** The level the mute toggle silenced, for the unmute return. */
    lastVolume,
    /** True while the volume sits at 0. */
    muted: () => volume() === 0,
    setGamma(next: number) {
      const clamped = clampGamma(next)
      if (clamped === gamma()) return
      persist(clamped, volume(), lastVolume())
    },
    /** One key press of gamma travel; a held key repeats into a ramp. */
    adjustGamma(steps: number) {
      store.setGamma(stepGamma(gamma(), steps))
    },
    resetGamma() {
      store.setGamma(GAMMA_NEUTRAL)
    },
    setVolume(next: number) {
      const clamped = clampVolume(next)
      if (clamped === volume() && (clamped === 0 || clamped === lastVolume())) return
      // A sounding level is the new mute memory; silencing keeps the old one.
      persist(gamma(), clamped, clamped > 0 ? clamped : lastVolume())
    },
    /** One key press of volume travel; from muted, one step up sounds quietly. */
    adjustVolume(steps: number) {
      store.setVolume(stepVolume(volume(), steps))
    },
    toggleMute() {
      const next = toggledMute(volume(), lastVolume())
      persist(gamma(), next.volume, next.lastVolume)
    },
  }
  return store
}

export type PreviewAdjustStore = ReturnType<typeof createPreviewAdjustStore>

function localStorageDeps(): PreviewAdjustStoreDeps {
  return {
    get: () => (typeof localStorage !== 'undefined' ? localStorage.getItem(PREVIEW_ADJUST_STORAGE_KEY) : null),
    set: (value) => {
      if (typeof localStorage !== 'undefined') localStorage.setItem(PREVIEW_ADJUST_STORAGE_KEY, value)
    },
  }
}

let singleton: PreviewAdjustStore | null = null

/** The app-wide preview-adjustment store; created lazily so importing in node tests is safe. */
export function previewAdjustStore() {
  if (!singleton) singleton = createPreviewAdjustStore(localStorageDeps())
  return singleton
}

/** Reset the module singleton between tests: the next call reads storage again. */
export function resetPreviewAdjustStoreForTests(): void {
  singleton = null
}
