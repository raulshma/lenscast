import { describe, expect, it } from 'vitest'
import {
  BALANCED_H264_PROFILE,
  LOW_LATENCY_H264_PROFILE,
  STEADY_H264_PROFILE,
  clampH264TuningProfile,
  h264HeaderBadge,
  identifyH264Profile,
  nextH264Preset,
  parseH264Tuning,
  pickH264BenchmarkWinner,
  resolveH264TuningProfile,
  scoreH264BenchmarkTrial,
  serializeH264Tuning,
} from './h264Tuning'
import { h264PlayerStats as stats } from './h264TestStats'

describe('clampH264TuningProfile', () => {
  it('takes the balanced value for every missing or non-finite field', () => {
    expect(clampH264TuningProfile(undefined)).toEqual(BALANCED_H264_PROFILE)
    expect(clampH264TuningProfile(null)).toEqual(BALANCED_H264_PROFILE)
    expect(clampH264TuningProfile({})).toEqual(BALANCED_H264_PROFILE)
    expect(clampH264TuningProfile({ maxInFlight: NaN, deferThreshold: Infinity, maxPaintWaitMs: Number.NaN }))
      .toEqual(BALANCED_H264_PROFILE)
  })

  it('clamps each field into its bounds and rounds to whole units', () => {
    expect(clampH264TuningProfile({ maxInFlight: 1, deferThreshold: -3, maxPaintWaitMs: 9999 }))
      .toEqual({ maxInFlight: 4, deferThreshold: 0, maxPaintWaitMs: 160 })
    expect(clampH264TuningProfile({ maxInFlight: 99, deferThreshold: 42, maxPaintWaitMs: -1 }))
      .toEqual({ maxInFlight: 32, deferThreshold: 8, maxPaintWaitMs: 0 })
    expect(clampH264TuningProfile({ maxInFlight: 16.6 })).toEqual({ ...BALANCED_H264_PROFILE, maxInFlight: 17 })
  })

  it('keeps the shipped Phase 3 values as the balanced preset', () => {
    expect(BALANCED_H264_PROFILE).toEqual({ maxInFlight: 16, deferThreshold: 3, maxPaintWaitMs: 80 })
    expect(LOW_LATENCY_H264_PROFILE).toEqual({ maxInFlight: 16, deferThreshold: 0, maxPaintWaitMs: 0 })
  })
})

describe('presets', () => {
  it('cycles auto → low → balanced → auto', () => {
    expect(nextH264Preset('auto')).toBe('low')
    expect(nextH264Preset('low')).toBe('balanced')
    expect(nextH264Preset('balanced')).toBe('auto')
  })

  it('resolves auto through the stored profile and manuals through their preset', () => {
    const autoProfile = { maxInFlight: 24, deferThreshold: 6, maxPaintWaitMs: 120 }
    expect(resolveH264TuningProfile('auto', autoProfile)).toEqual(autoProfile)
    expect(resolveH264TuningProfile('low', autoProfile)).toEqual(LOW_LATENCY_H264_PROFILE)
    expect(resolveH264TuningProfile('balanced', autoProfile)).toEqual(BALANCED_H264_PROFILE)
  })
})

describe('persisted tuning document', () => {
  it('round-trips preset and auto profile through the clamped forms', () => {
    const raw = serializeH264Tuning({ preset: 'auto', autoProfile: { maxInFlight: 99, deferThreshold: 6, maxPaintWaitMs: 120 } })
    expect(parseH264Tuning(raw)).toEqual({
      preset: 'auto',
      autoProfile: { maxInFlight: 32, deferThreshold: 6, maxPaintWaitMs: 120 },
    })
  })

  it('reads unreadable storage as the defaults, never a wedge', () => {
    const defaults = { preset: 'auto', autoProfile: BALANCED_H264_PROFILE }
    expect(parseH264Tuning(null)).toEqual(defaults)
    expect(parseH264Tuning('not json')).toEqual(defaults)
    expect(parseH264Tuning('[1,2]')).toEqual(defaults)
    expect(parseH264Tuning('{"preset":"loud","autoProfile":7}')).toEqual(defaults)
  })

  it('keeps a manual preset and clamps a partial auto profile field-by-field', () => {
    expect(parseH264Tuning('{"preset":"low","autoProfile":{"maxInFlight":8}}')).toEqual({
      preset: 'low',
      autoProfile: { maxInFlight: 8, deferThreshold: 3, maxPaintWaitMs: 80 },
    })
  })
})

describe('benchmark scoring', () => {
  it('cannot be won by a trial that painted nothing', () => {
    expect(scoreH264BenchmarkTrial(stats({ draws: 0 }), 4000)).toBe(Infinity)
    expect(pickH264BenchmarkWinner([
      { id: 'low', profile: LOW_LATENCY_H264_PROFILE, stats: stats({ draws: 0 }), },
      { id: 'balanced', profile: BALANCED_H264_PROFILE, stats: stats({ draws: 0 }) },
    ], 4000)).toBeNull()
  })

  it('picks low latency on a fast device where every frame paints', () => {
    const winner = pickH264BenchmarkWinner([
      { id: 'low', profile: LOW_LATENCY_H264_PROFILE, stats: stats({ draws: 120, decodeLatencyAvgMs: 15, drawAvgMs: 4 }) },
      { id: 'balanced', profile: BALANCED_H264_PROFILE, stats: stats({ draws: 104, coalesced: 16, decodeLatencyAvgMs: 15, drawAvgMs: 4 }) },
      { id: 'steady', profile: { maxInFlight: 24, deferThreshold: 6, maxPaintWaitMs: 120 }, stats: stats({ draws: 92, coalesced: 28, decodeLatencyAvgMs: 15, drawAvgMs: 4 }) },
    ], 4000)
    expect(winner?.id).toBe('low')
  })

  it('picks balanced when painting is expensive and low latency resyncs', () => {
    const winner = pickH264BenchmarkWinner([
      {
        id: 'low', profile: LOW_LATENCY_H264_PROFILE,
        stats: stats({ draws: 40, coalesced: 60, resyncs: 1, decodeLatencyAvgMs: 90, drawAvgMs: 65, maxPaintGapMs: 400 }),
      },
      {
        id: 'balanced', profile: BALANCED_H264_PROFILE,
        stats: stats({ draws: 80, coalesced: 24, decodeLatencyAvgMs: 40, drawAvgMs: 20, maxPaintGapMs: 120 }),
      },
      {
        id: 'steady', profile: { maxInFlight: 24, deferThreshold: 6, maxPaintWaitMs: 120 },
        stats: stats({ draws: 76, coalesced: 28, decodeLatencyAvgMs: 40, drawAvgMs: 20, maxPaintGapMs: 110 }),
      },
    ], 4000)
    expect(winner?.id).toBe('balanced')
  })

  it('breaks an exact tie toward balanced, then low, then steady', () => {
    const tied = stats({})
    const winner = pickH264BenchmarkWinner([
      { id: 'steady', profile: { maxInFlight: 24, deferThreshold: 6, maxPaintWaitMs: 120 }, stats: tied },
      { id: 'low', profile: LOW_LATENCY_H264_PROFILE, stats: tied },
      { id: 'balanced', profile: BALANCED_H264_PROFILE, stats: tied },
    ], 4000)
    expect(winner?.id).toBe('balanced')
  })
})

describe('h264HeaderBadge', () => {
  const base = { preset: 'auto' as const, autoProfile: BALANCED_H264_PROFILE, benchmarking: false, livePreview: true }

  it('is absent with no live preview when not benchmarking', () => {
    expect(h264HeaderBadge({ ...base, livePreview: false })).toBeNull()
  })

  it('a run in flight outranks the profile and the rung gate', () => {
    expect(h264HeaderBadge({ ...base, benchmarking: true })).toEqual({ kind: 'benchmarking' })
    expect(h264HeaderBadge({ ...base, benchmarking: true, livePreview: false })).toEqual({ kind: 'benchmarking' })
  })

  it('shows the auto default as balanced via auto', () => {
    expect(h264HeaderBadge(base)).toEqual({ kind: 'profile', profile: 'balanced', viaAuto: true })
  })

  it('names a benchmark winner applied under auto', () => {
    expect(h264HeaderBadge({ ...base, autoProfile: STEADY_H264_PROFILE })).toEqual({
      kind: 'profile',
      profile: 'steady',
      viaAuto: true,
    })
    expect(h264HeaderBadge({ ...base, autoProfile: LOW_LATENCY_H264_PROFILE })).toEqual({
      kind: 'profile',
      profile: 'low',
      viaAuto: true,
    })
  })

  it('names manual presets as not via auto', () => {
    expect(h264HeaderBadge({ ...base, preset: 'low' })).toEqual({ kind: 'profile', profile: 'low', viaAuto: false })
    expect(h264HeaderBadge({ ...base, preset: 'balanced' })).toEqual({
      kind: 'profile',
      profile: 'balanced',
      viaAuto: false,
    })
  })

  it('identifies exact candidates and reports any other clamped profile as custom', () => {
    expect(identifyH264Profile(LOW_LATENCY_H264_PROFILE)).toBe('low')
    expect(identifyH264Profile(BALANCED_H264_PROFILE)).toBe('balanced')
    expect(identifyH264Profile(STEADY_H264_PROFILE)).toBe('steady')
    // The serialize test's own clamped document and a one-field drift off
    // balanced are in bounds but match no candidate.
    expect(identifyH264Profile({ maxInFlight: 32, deferThreshold: 6, maxPaintWaitMs: 120 })).toBe('custom')
    expect(identifyH264Profile({ maxInFlight: 16, deferThreshold: 3, maxPaintWaitMs: 81 })).toBe('custom')
  })

  it('shows a non-candidate auto profile as custom, never as balanced', () => {
    expect(h264HeaderBadge({ ...base, autoProfile: { maxInFlight: 32, deferThreshold: 6, maxPaintWaitMs: 120 } })).toEqual({
      kind: 'profile',
      profile: 'custom',
      viaAuto: true,
    })
  })
})
