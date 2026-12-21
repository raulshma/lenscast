import { describe, expect, it } from 'vitest'
import {
  BALANCED_H264_PROFILE,
  LOW_LATENCY_H264_PROFILE,
  STEADY_H264_PROFILE,
  type H264BenchmarkHandle,
  type H264PlayerStats,
} from '../video/h264Tuning'
import { createH264TuningStore, type H264TuningStoreDeps } from './h264TuningStore'

function memoryDeps(initial: string | null = null) {
  let stored = initial
  const deps: H264TuningStoreDeps = {
    get: () => stored,
    set: (value) => { stored = value },
  }
  return { deps, read: () => stored }
}

function stats(partial: Partial<H264PlayerStats>): H264PlayerStats {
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

const instantSleep = () => Promise.resolve()

describe('h264TuningStore presets', () => {
  it('defaults to auto resolving to balanced, with nothing stored', () => {
    const { deps } = memoryDeps()
    const store = createH264TuningStore(deps)
    expect(store.preset()).toBe('auto')
    expect(store.profile()).toEqual(BALANCED_H264_PROFILE)
  })

  it('cycles presets, persists each choice, and resolves manuals over auto', () => {
    const { deps, read } = memoryDeps(
      '{"preset":"auto","autoProfile":{"maxInFlight":24,"deferThreshold":6,"maxPaintWaitMs":120}}',
    )
    const store = createH264TuningStore(deps)
    expect(store.profile()).toEqual(STEADY_H264_PROFILE)
    store.cyclePreset()
    expect(store.preset()).toBe('low')
    expect(store.profile()).toEqual(LOW_LATENCY_H264_PROFILE)
    expect(read()).toContain('"preset":"low"')
    store.cyclePreset()
    expect(store.preset()).toBe('balanced')
    store.cyclePreset()
    expect(store.preset()).toBe('auto')
    expect(store.profile()).toEqual(STEADY_H264_PROFILE)
  })

  it('keeps the session choice when persistence fails', () => {
    const store = createH264TuningStore({
      get: () => null,
      set: () => { throw new Error('quota') },
    })
    store.setPreset('low')
    expect(store.preset()).toBe('low')
    expect(store.profile()).toEqual(LOW_LATENCY_H264_PROFILE)
  })
})

describe('h264TuningStore benchmark', () => {
  it('trials each candidate live, applies the winner as auto, and persists it', async () => {
    const { deps, read } = memoryDeps()
    const store = createH264TuningStore(deps, { sleep: instantSleep, trialMs: 1000 })
    const profilesAtReset: unknown[] = []
    const snapshots = [
      // low: paints everything, fastest device — wins.
      stats({ draws: 120, decodeLatencyAvgMs: 15, drawAvgMs: 4 }),
      stats({ draws: 104, coalesced: 16, decodeLatencyAvgMs: 15, drawAvgMs: 4 }),
      stats({ draws: 92, coalesced: 28, decodeLatencyAvgMs: 15, drawAvgMs: 4 }),
    ]
    let resetCount = 0
    const handle: H264BenchmarkHandle = {
      resetStats: () => { profilesAtReset.push(store.profile()); resetCount++ },
      snapshotStats: () => snapshots[resetCount - 1],
    }
    store.setActivePlayer(handle)
    store.setPreset('balanced')

    const winner = await store.runBenchmark()

    expect(winner?.id).toBe('low')
    expect(profilesAtReset).toEqual([LOW_LATENCY_H264_PROFILE, BALANCED_H264_PROFILE, STEADY_H264_PROFILE])
    expect(store.benchmarking()).toBe(false)
    expect(store.preset()).toBe('auto')
    expect(store.autoProfile()).toEqual(LOW_LATENCY_H264_PROFILE)
    expect(store.profile()).toEqual(LOW_LATENCY_H264_PROFILE)
    expect(read()).toContain('"preset":"auto"')
    expect(read()).toContain('"deferThreshold":0')
  })

  it('applies nothing when no player is live, or none painted a frame', async () => {
    const { deps, read } = memoryDeps()
    const store = createH264TuningStore(deps, { sleep: instantSleep, trialMs: 1000 })
    expect(await store.runBenchmark()).toBeNull()
    expect(read()).toBeNull()

    store.setActivePlayer({ resetStats: () => {}, snapshotStats: () => stats({ draws: 0 }) })
    expect(await store.runBenchmark()).toBeNull()
    expect(store.autoProfile()).toEqual(BALANCED_H264_PROFILE)
    expect(read()).toBeNull()
    expect(store.benchmarking()).toBe(false)
  })

  it('aborts cleanly when the player goes away mid-benchmark', async () => {
    const { deps } = memoryDeps()
    const pendingSleeps: Array<() => void> = []
    const store = createH264TuningStore(deps, {
      trialMs: 1000,
      sleep: () => new Promise<void>((resolve) => { pendingSleeps.push(resolve) }),
    })
    store.setActivePlayer({ resetStats: () => {}, snapshotStats: () => stats({}) })

    const run = store.runBenchmark()
    expect(store.benchmarking()).toBe(true)
    // The first candidate's trial is now sleeping; the rung tears down.
    store.setActivePlayer(null)
    pendingSleeps.shift()?.()
    // Let the loop reach its post-sleep abort check.
    await Promise.resolve()

    expect(await run).toBeNull()
    expect(store.benchmarking()).toBe(false)
    expect(store.profile()).toEqual(BALANCED_H264_PROFILE)
  })

  it('refuses a second run while one is already in flight', async () => {
    const { deps } = memoryDeps()
    const pendingSleeps: Array<() => void> = []
    const store = createH264TuningStore(deps, {
      trialMs: 1000,
      sleep: () => new Promise<void>((resolve) => { pendingSleeps.push(resolve) }),
    })
    store.setActivePlayer({ resetStats: () => {}, snapshotStats: () => stats({}) })

    const run = store.runBenchmark()
    expect(store.benchmarking()).toBe(true)
    expect(await store.runBenchmark()).toBeNull()

    pendingSleeps.shift()?.()
    await Promise.resolve()
    pendingSleeps.shift()?.()
    await Promise.resolve()
    pendingSleeps.shift()?.()
    expect(await run).not.toBeNull()
    expect(store.benchmarking()).toBe(false)
  })

  it('ignores preset changes while a benchmark is running', async () => {
    const { deps } = memoryDeps()
    const pendingSleeps: Array<() => void> = []
    const store = createH264TuningStore(deps, {
      trialMs: 1000,
      sleep: () => new Promise<void>((resolve) => { pendingSleeps.push(resolve) }),
    })
    store.setActivePlayer({ resetStats: () => {}, snapshotStats: () => stats({}) })

    const run = store.runBenchmark()
    store.cyclePreset()
    expect(store.preset()).toBe('auto')
    pendingSleeps.shift()?.()
    await Promise.resolve()
    pendingSleeps.shift()?.()
    await Promise.resolve()
    pendingSleeps.shift()?.()
    const winner = await run
    expect(winner).not.toBeNull()
    expect(store.preset()).toBe('auto')
  })
})
