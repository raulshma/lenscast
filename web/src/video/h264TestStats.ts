import type { H264PlayerStats } from './h264Tuning'

/** The tuning suites' shared stats factory: a plausible full trial window,
 *  overridable per test (was copied verbatim in h264Tuning.test.ts and
 *  h264TuningStore.test.ts). */
export function h264PlayerStats(partial: Partial<H264PlayerStats> = {}): H264PlayerStats {
  return {
    submits: 120,
    outputs: 120,
    draws: 120,
    coalesced: 0,
    resyncs: 0,
    maxInFlight: 2,
    decodeLatencyAvgMs: 20,
    decodeLatencyMaxMs: 40,
    drawAvgMs: 5,
    drawMaxMs: 10,
    maxPaintGapMs: 66,
    ...partial,
  }
}
