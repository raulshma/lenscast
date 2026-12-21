import { createSignal } from 'solid-js'
import {
  H264_BENCHMARK_CANDIDATES,
  H264_BENCHMARK_TRIAL_MS,
  clampH264TuningProfile,
  nextH264Preset,
  parseH264Tuning,
  pickH264BenchmarkWinner,
  resolveH264TuningProfile,
  serializeH264Tuning,
  type H264BenchmarkHandle,
  type H264BenchmarkTrial,
  type H264BenchmarkWinner,
  type H264Preset,
  type H264TuningProfile,
} from '../video/h264Tuning'

// The H.264 tuning store (issue #46): this browser's view preference in the
// previewAdjustStore / playerModeStore shape — a pure parse of what storage
// holds (video/h264Tuning), a lazy localStorage singleton, and a storage
// failure that keeps the choice for the session. The player reads
// [profile] per frame, so a preset cycle — or a benchmark trial switching
// profiles under a live stream — takes effect on the next chunk/paint with
// no socket or decoder restart.
//
// The benchmark is the manual button's engine: it registers the live
// player's counters ([setActivePlayer], wired in usePreviewRungs), then
// runs each candidate profile for one live trial window and keeps the
// winner as the `auto` profile. Trials run on the real stream the viewer
// is watching — there is no synthetic video to measure against, and the
// real thing is the workload that matters. A trial that paints nothing
// (hidden tab, stalled rung) scores Infinity in the pure policy, so a
// benchmark run with no live H.264 playback applies nothing.

export const H264_TUNING_STORAGE_KEY = 'lenscast.h264Tuning'

export interface H264TuningStoreDeps {
  get(): string | null
  set(value: string): void
}

export interface H264TuningStoreOptions {
  /** The trial wait between candidate switches; tests inject an instant one. */
  sleep?: (ms: number) => Promise<void>
  trialMs?: number
}

function defaultSleep(ms: number): Promise<void> {
  return new Promise((resolve) => setTimeout(resolve, ms))
}

export function createH264TuningStore(deps: H264TuningStoreDeps, options: H264TuningStoreOptions = {}) {
  const sleep = options.sleep ?? defaultSleep
  const trialMs = options.trialMs ?? H264_BENCHMARK_TRIAL_MS
  const initial = parseH264Tuning(deps.get())
  const [presetSignal, setPresetSignal] = createSignal<H264Preset>(initial.preset)
  const [autoProfileSignal, setAutoProfileSignal] = createSignal<H264TuningProfile>(initial.autoProfile)
  // The candidate under trial; its presence overrides preset resolution.
  const [trialProfileSignal, setTrialProfileSignal] = createSignal<H264TuningProfile | null>(null)
  const [benchmarkingSignal, setBenchmarkingSignal] = createSignal(false)
  // The live player's counters, registered by usePreviewRungs while the
  // H.264 rung is up. A plain field, not a signal: nothing renders from it.
  let activePlayer: H264BenchmarkHandle | null = null

  function persist() {
    try {
      deps.set(serializeH264Tuning({ preset: presetSignal(), autoProfile: autoProfileSignal() }))
    } catch {
      // Storage failures (full, private mode) keep the choice for this session.
    }
  }

  const store = {
    preset: presetSignal,
    /** The stored auto profile (the last benchmark winner, balanced until then). */
    autoProfile: autoProfileSignal,
    benchmarking: benchmarkingSignal,
    /** The profile in force — a trial candidate while benchmarking, else the
     *  preset resolution. The player calls this per frame. */
    profile(): H264TuningProfile {
      const trial = trialProfileSignal()
      return trial !== null ? clampH264TuningProfile(trial) : resolveH264TuningProfile(presetSignal(), autoProfileSignal())
    },
    setPreset(next: H264Preset) {
      if (benchmarkingSignal()) return
      if (next === presetSignal()) return
      setPresetSignal(next)
      persist()
    },
    cyclePreset() {
      store.setPreset(nextH264Preset(presetSignal()))
    },
    setActivePlayer(handle: H264BenchmarkHandle | null) {
      activePlayer = handle
    },
    /** Run the manual benchmark on the live H.264 player: each candidate
     *  gets one window with fresh counters, the winner becomes the stored
     *  auto profile (and the preset returns to `auto` so it takes effect).
     *  Null when no player is live or no candidate painted a frame — the
     *  previous tuning then stands untouched. */
    async runBenchmark(): Promise<H264BenchmarkWinner | null> {
      const handle = activePlayer
      if (handle === null || benchmarkingSignal()) return null
      setBenchmarkingSignal(true)
      try {
        const trials: H264BenchmarkTrial[] = []
        for (const candidate of H264_BENCHMARK_CANDIDATES) {
          if (activePlayer !== handle) return null
          setTrialProfileSignal(candidate.profile)
          handle.resetStats()
          await sleep(trialMs)
          if (activePlayer !== handle) return null
          trials.push({ id: candidate.id, profile: candidate.profile, stats: handle.snapshotStats() })
        }
        const winner = pickH264BenchmarkWinner(trials, trialMs)
        if (winner !== null) {
          setAutoProfileSignal(clampH264TuningProfile(winner.profile))
          setPresetSignal('auto')
          persist()
        }
        return winner
      } finally {
        setTrialProfileSignal(null)
        setBenchmarkingSignal(false)
      }
    },
  }
  return store
}

export type H264TuningStore = ReturnType<typeof createH264TuningStore>

function localStorageDeps(): H264TuningStoreDeps {
  return {
    get: () => (typeof localStorage !== 'undefined' ? localStorage.getItem(H264_TUNING_STORAGE_KEY) : null),
    set: (value) => {
      if (typeof localStorage !== 'undefined') localStorage.setItem(H264_TUNING_STORAGE_KEY, value)
    },
  }
}

let singleton: H264TuningStore | null = null

/** The app-wide store; created lazily so importing in node tests is safe. */
export function h264TuningStore() {
  if (!singleton) singleton = createH264TuningStore(localStorageDeps())
  return singleton
}

/** Reset the module singleton between tests: the next call reads storage again. */
export function resetH264TuningStoreForTests(): void {
  singleton = null
}
