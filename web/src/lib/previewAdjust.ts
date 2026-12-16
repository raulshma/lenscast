// Preview adjustment (issue #45): the live picture's client-side gamma and
// the live-audio volume — pure rules over plain numbers, the lib/doubleTap
// shape. The persisted state is lib/previewAdjustStore; this module owns the
// ranges, steps, clamping/rounding, and the mute memory, so every writer
// (keys, fullscreen swipe, the Android port's twin policy) lands on the same
// grid and the same semantics.
//
// Gamma's direction, pinned once: a HIGHER gamma lifts the shadows (dark
// corners come up; highlights stay put). The applied curve is
// `out = in^(1/γ)` — γ = 2 is exponent 0.5 (shadow-lifting), γ = 0.5 is
// exponent 2 (crushed shadows for a blown-out night frame), γ = 1 is the
// identity and the one value that must cost nothing (see GAMMA_FILTER_ID's
// use in StreamPreview).

export const GAMMA_MIN = 0.5
export const GAMMA_MAX = 2.0
export const GAMMA_STEP = 0.05
export const GAMMA_NEUTRAL = 1

export const VOLUME_MIN = 0
export const VOLUME_MAX = 1
export const VOLUME_STEP = 0.05

/** The SVG filter's id in StreamPreview — the `url(#…)` a non-neutral gamma carries. */
export const GAMMA_FILTER_ID = 'lenscast-gamma'

function roundToStep(value: number, step: number): number {
  // toFixed rides the binary tail off the grid (1.15000000000000004 -> 1.15),
  // so stored and displayed values are the short decimal a human typed.
  return Number((Math.round(value / step) * step).toFixed(2))
}

/** Any input lands on the gamma grid: non-finite is neutral, never a wedge. */
export function clampGamma(value: number): number {
  if (!Number.isFinite(value)) return GAMMA_NEUTRAL
  return Math.min(GAMMA_MAX, Math.max(GAMMA_MIN, roundToStep(value, GAMMA_STEP)))
}

/** One key press = [steps] grid steps (auto-repeat ramps by holding). */
export function stepGamma(current: number, steps: number): number {
  return clampGamma(clampGamma(current) + steps * GAMMA_STEP)
}

export function gammaIsNeutral(gamma: number): boolean {
  return clampGamma(gamma) === GAMMA_NEUTRAL
}

/** The feComponentTransfer exponent for a gamma: `out = in^exponent`. */
export function gammaExponent(gamma: number): number {
  return 1 / clampGamma(gamma)
}

/**
 * The CSS filter value for a gamma: the SVG gamma filter away from neutral,
 * and `none` at neutral — no filter means the element composites exactly as
 * it did before this feature existed, at every rung, on every engine.
 */
export function gammaCssFilter(gamma: number): string {
  return gammaIsNeutral(gamma) ? 'none' : `url(#${GAMMA_FILTER_ID})`
}

/** Any input lands on the volume grid: non-finite is full volume. */
export function clampVolume(value: number): number {
  if (!Number.isFinite(value)) return VOLUME_MAX
  return Math.min(VOLUME_MAX, Math.max(VOLUME_MIN, roundToStep(value, VOLUME_STEP)))
}

export function stepVolume(current: number, steps: number): number {
  return clampVolume(clampVolume(current) + steps * VOLUME_STEP)
}

/**
 * The mute toggle's memory: muting remembers the level it silenced;
 * unmuting returns to it (full volume when nothing was ever remembered —
 * there is no stored 0 to restore to).
 */
export function toggledMute(volume: number, lastVolume: number): { volume: number; lastVolume: number } {
  const current = clampVolume(volume)
  const remembered = clampVolume(lastVolume)
  if (current > VOLUME_MIN) return { volume: VOLUME_MIN, lastVolume: current }
  return { volume: remembered > VOLUME_MIN ? remembered : VOLUME_MAX, lastVolume: remembered }
}

export interface PreviewAdjustValues {
  gamma: number
  volume: number
  lastVolume: number
}

export const DEFAULT_PREVIEW_ADJUST: PreviewAdjustValues = {
  gamma: GAMMA_NEUTRAL,
  volume: VOLUME_MAX,
  lastVolume: VOLUME_MAX,
}

/** The stored document — JSON, or anything at all: unreadable is the defaults. */
export function parsePreviewAdjust(raw: string | null): PreviewAdjustValues {
  if (!raw) return { ...DEFAULT_PREVIEW_ADJUST }
  try {
    const parsed: unknown = JSON.parse(raw)
    if (parsed === null || typeof parsed !== 'object' || Array.isArray(parsed)) return { ...DEFAULT_PREVIEW_ADJUST }
    const doc = parsed as Record<string, unknown>
    const num = (key: string): number | undefined => {
      const value = doc[key]
      return typeof value === 'number' ? value : undefined
    }
    return {
      gamma: clampGamma(num('gamma') ?? GAMMA_NEUTRAL),
      volume: clampVolume(num('volume') ?? VOLUME_MAX),
      lastVolume: clampVolume(num('lastVolume') ?? VOLUME_MAX),
    }
  } catch {
    return { ...DEFAULT_PREVIEW_ADJUST }
  }
}

/** The values as stored: already clamped, so a reload reads back what was set. */
export function serializePreviewAdjust(values: PreviewAdjustValues): string {
  return JSON.stringify({
    gamma: clampGamma(values.gamma),
    volume: clampVolume(values.volume),
    lastVolume: clampVolume(values.lastVolume),
  })
}
