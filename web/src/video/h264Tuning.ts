// H.264 preview tuning (issue #46, phase 3 follow-up): the two knobs the
// backlog bound introduced — how many chunks may be in flight before the
// decoder is discarded and restarted at a keyframe ([maxInFlight]), and how
// aggressively painting waits for a burst to drain so superseded frames are
// coalesced instead of drawn ([deferThreshold] + [maxPaintWaitMs]). The
// right values depend on the VIEWER's device: a fast hardware decoder wants
// paint-every-frame, a software decoder with an expensive canvas wants
// coalescing, and no single constant serves both (the fixed threshold of 3
// throttles a ~100 ms-latency decoder to ~10 fps paints).
//
// This module is the pure half: presets, bounds, the persisted document,
// and the benchmark's scoring. lib/h264TuningStore holds the signals and
// orchestration; video/h264Player consumes a resolved profile per frame.

export interface H264TuningProfile {
  /** Discard-and-resync once this many chunks are submitted-but-unoutput. */
  maxInFlight: number
  /** Defer a paint while at least this many remain in flight; 0 never defers. */
  deferThreshold: number
  /** How long a paint may wait for queued outputs to replace its frame. */
  maxPaintWaitMs: number
}

export const H264_MAX_IN_FLIGHT_MIN = 4
export const H264_MAX_IN_FLIGHT_MAX = 32
export const H264_DEFER_THRESHOLD_MIN = 0
export const H264_DEFER_THRESHOLD_MAX = 8
export const H264_PAINT_WAIT_MIN_MS = 0
export const H264_PAINT_WAIT_MAX_MS = 160

/** The Phase 3 defaults: the fixed profile the backlog bound shipped with. */
export const BALANCED_H264_PROFILE: H264TuningProfile = {
  maxInFlight: 16,
  deferThreshold: 3,
  maxPaintWaitMs: 80,
}

/** Paint every output frame as soon as it lands; the cap is the only guard. */
export const LOW_LATENCY_H264_PROFILE: H264TuningProfile = {
  maxInFlight: 16,
  deferThreshold: 0,
  maxPaintWaitMs: 0,
}

/** Coalesce harder and tolerate deeper bursts before resyncing. A benchmark
 *  candidate only — not a user preset: its extra paint delay is a price a
 *  slow canvas pays willingly, never a default a fast one should inherit. */
export const STEADY_H264_PROFILE: H264TuningProfile = {
  maxInFlight: 24,
  deferThreshold: 6,
  maxPaintWaitMs: 120,
}

function clampInt(value: number | undefined, min: number, max: number, fallback: number): number {
  if (typeof value !== 'number' || !Number.isFinite(value)) return fallback
  return Math.min(max, Math.max(min, Math.round(value)))
}

/** Any input lands inside the bounds: missing/non-finite fields take the
 *  balanced value, so a hostile or stale stored document can never wedge
 *  the player outside the ranges the benchmark was measured against. */
export function clampH264TuningProfile(
  input: Partial<H264TuningProfile> | null | undefined,
): H264TuningProfile {
  const balanced = BALANCED_H264_PROFILE
  return {
    maxInFlight: clampInt(input?.maxInFlight, H264_MAX_IN_FLIGHT_MIN, H264_MAX_IN_FLIGHT_MAX, balanced.maxInFlight),
    deferThreshold: clampInt(input?.deferThreshold, H264_DEFER_THRESHOLD_MIN, H264_DEFER_THRESHOLD_MAX, balanced.deferThreshold),
    maxPaintWaitMs: clampInt(input?.maxPaintWaitMs, H264_PAINT_WAIT_MIN_MS, H264_PAINT_WAIT_MAX_MS, balanced.maxPaintWaitMs),
  }
}

export type H264Preset = 'auto' | 'low' | 'balanced'

export const H264_PRESET_ORDER: readonly H264Preset[] = ['auto', 'low', 'balanced']

/** The manual presets: `auto` resolves through the benchmark's stored
 *  winner, these two are fixed profiles the operator can always fall back to. */
export const H264_MANUAL_PRESETS: Record<Exclude<H264Preset, 'auto'>, H264TuningProfile> = {
  low: LOW_LATENCY_H264_PROFILE,
  balanced: BALANCED_H264_PROFILE,
}

/** One step of the preset cycle button: auto → low → balanced → auto. */
export function nextH264Preset(preset: H264Preset): H264Preset {
  const index = H264_PRESET_ORDER.indexOf(preset)
  return H264_PRESET_ORDER[(index + 1) % H264_PRESET_ORDER.length]
}

/** The profile in force: the benchmark's winner under `auto`, else the preset. */
export function resolveH264TuningProfile(preset: H264Preset, autoProfile: H264TuningProfile): H264TuningProfile {
  return preset === 'auto' ? clampH264TuningProfile(autoProfile) : clampH264TuningProfile(H264_MANUAL_PRESETS[preset])
}

export type H264BadgeProfileId = 'low' | 'balanced' | 'steady' | 'custom'

export type H264HeaderBadge =
  | { kind: 'benchmarking' }
  | { kind: 'profile'; profile: H264BadgeProfileId; viaAuto: boolean }

function sameProfile(a: H264TuningProfile, b: H264TuningProfile): boolean {
  return a.maxInFlight === b.maxInFlight && a.deferThreshold === b.deferThreshold && a.maxPaintWaitMs === b.maxPaintWaitMs
}

/** Which named profile this is, by exact value. A clamped stored document
 *  can land in bounds without matching any candidate (hand-edited, stale,
 *  or a future tuning) — that reads `custom`, never a guessed name, so the
 *  badge always mirrors the tuning actually in force. */
export function identifyH264Profile(profile: H264TuningProfile): H264BadgeProfileId {
  if (sameProfile(profile, LOW_LATENCY_H264_PROFILE)) return 'low'
  if (sameProfile(profile, STEADY_H264_PROFILE)) return 'steady'
  if (sameProfile(profile, BALANCED_H264_PROFILE)) return 'balanced'
  return 'custom'
}

/** What the header strip badge shows for the tuning state: a run in flight
 *  outranks the profile it is measuring; with no live preview there is
 *  no badge. While the preview is up the badge always shows (even the
 *  auto/balanced default) so the tuning state is discoverable from the
 *  header, not only from the preview action bar. */
export function h264HeaderBadge(input: {
  preset: H264Preset
  autoProfile: H264TuningProfile
  benchmarking: boolean
  /** The live preview is up (any rung): the badge mirrors the stored
   *  tuning that governs the H.264 rung, so the state reads from the
   *  header even before the operator stages that rung. */
  livePreview: boolean
}): H264HeaderBadge | null {
  if (input.benchmarking) return { kind: 'benchmarking' }
  if (!input.livePreview) return null
  const resolved = resolveH264TuningProfile(input.preset, input.autoProfile)
  return { kind: 'profile', profile: identifyH264Profile(resolved), viaAuto: input.preset === 'auto' }
}

export interface H264TuningValues {
  preset: H264Preset
  autoProfile: H264TuningProfile
}

export const DEFAULT_H264_TUNING: H264TuningValues = {
  preset: 'auto',
  autoProfile: BALANCED_H264_PROFILE,
}

/** The stored document — JSON, or anything at all: unreadable is the defaults. */
export function parseH264Tuning(raw: string | null): H264TuningValues {
  if (!raw) return { preset: DEFAULT_H264_TUNING.preset, autoProfile: { ...DEFAULT_H264_TUNING.autoProfile } }
  try {
    const parsed: unknown = JSON.parse(raw)
    if (parsed === null || typeof parsed !== 'object' || Array.isArray(parsed)) {
      return { preset: DEFAULT_H264_TUNING.preset, autoProfile: { ...DEFAULT_H264_TUNING.autoProfile } }
    }
    const doc = parsed as Record<string, unknown>
    const preset: H264Preset = doc.preset === 'low' || doc.preset === 'balanced' ? doc.preset : 'auto'
    const autoDoc = doc.autoProfile !== null && typeof doc.autoProfile === 'object' && !Array.isArray(doc.autoProfile)
      ? (doc.autoProfile as Partial<H264TuningProfile>)
      : undefined
    return { preset, autoProfile: clampH264TuningProfile(autoDoc) }
  } catch {
    return { preset: DEFAULT_H264_TUNING.preset, autoProfile: { ...DEFAULT_H264_TUNING.autoProfile } }
  }
}

/** The values as stored: already clamped, so a reload reads back what was set. */
export function serializeH264Tuning(values: H264TuningValues): string {
  return JSON.stringify({
    preset: values.preset,
    autoProfile: clampH264TuningProfile(values.autoProfile),
  })
}

/** What one live trial measured, in the player's own counters. Averages are
 *  over the trial window; `maxPaintGapMs` excludes the first paint after a
 *  reset so a trial never inherits the previous candidate's stall. */
export interface H264PlayerStats {
  submits: number
  outputs: number
  draws: number
  coalesced: number
  resyncs: number
  maxInFlight: number
  decodeLatencyAvgMs: number
  decodeLatencyMaxMs: number
  drawAvgMs: number
  drawMaxMs: number
  maxPaintGapMs: number
}

/** The handle the benchmark drives: the live player's counters, no more. */
export interface H264BenchmarkHandle {
  snapshotStats(): H264PlayerStats
  resetStats(): void
}

export type H264BenchmarkCandidateId = 'low' | 'balanced' | 'steady'

export interface H264BenchmarkCandidate {
  id: H264BenchmarkCandidateId
  profile: H264TuningProfile
}

/** The trial order: least paint delay first, most coalescing last. */
export const H264_BENCHMARK_CANDIDATES: readonly H264BenchmarkCandidate[] = [
  { id: 'low', profile: LOW_LATENCY_H264_PROFILE },
  { id: 'balanced', profile: BALANCED_H264_PROFILE },
  { id: 'steady', profile: STEADY_H264_PROFILE },
]

/** One trial's live window: long enough for ~120 frames at 30 fps, short
 *  enough that three trials stay a coffee break, not an appointment. */
export const H264_BENCHMARK_TRIAL_MS = 4_000

/** Lower is better. A resync (discard + wait-for-keyframe) costs seconds of
 *  frozen picture, so it outweighs everything; a paint gap past 150 ms is a
 *  visible stall; frame age (decode latency + draw cost) is the standing
 *  delay; coalescing is a mild price paid for paint headroom; paints per
 *  second is the smoothness being bought. A trial that painted nothing —
 *  hidden tab, stalled decoder — scores Infinity and can never win. */
export function scoreH264BenchmarkTrial(stats: H264PlayerStats, durationMs: number): number {
  if (stats.draws <= 0 || durationMs <= 0) return Infinity
  const drawsPerSecond = stats.draws / (durationMs / 1000)
  const coalescedRatio = stats.outputs > 0 ? stats.coalesced / stats.outputs : 0
  const ageMs = stats.decodeLatencyAvgMs + stats.drawAvgMs
  const stallExcessMs = Math.max(0, stats.maxPaintGapMs - 150)
  return stats.resyncs * 5000 + stallExcessMs * 2 + ageMs + coalescedRatio * 250 - drawsPerSecond * 5
}

export interface H264BenchmarkTrial {
  id: H264BenchmarkCandidateId
  profile: H264TuningProfile
  stats: H264PlayerStats
}

export interface H264BenchmarkWinner {
  id: H264BenchmarkCandidateId
  profile: H264TuningProfile
  stats: H264PlayerStats
  score: number
}

// Ties go to the least surprising profile: balanced (the shipped default),
// then low-latency, then steady.
const WINNER_PREFERENCE: Record<H264BenchmarkCandidateId, number> = {
  balanced: 0,
  low: 1,
  steady: 2,
}

/** The winning trial, or null when no candidate painted a single frame. */
export function pickH264BenchmarkWinner(
  trials: readonly H264BenchmarkTrial[],
  durationMs: number,
): H264BenchmarkWinner | null {
  let best: H264BenchmarkWinner | null = null
  for (const trial of trials) {
    const score = scoreH264BenchmarkTrial(trial.stats, durationMs)
    if (!Number.isFinite(score)) continue
    if (
      best === null ||
      score < best.score - 1e-9 ||
      (Math.abs(score - best.score) <= 1e-9 && WINNER_PREFERENCE[trial.id] < WINNER_PREFERENCE[best.id])
    ) {
      best = { id: trial.id, profile: trial.profile, stats: trial.stats, score }
    }
  }
  return best
}
