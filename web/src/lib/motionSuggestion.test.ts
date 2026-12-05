import { describe, expect, it } from 'vitest'
import detectionStatsFixture from '../../contract/detection-stats.json'
import {
  ML_CLASS_GROUPS,
  mlClassOf,
  motionSuggestions,
  scorePercent,
  suppressedWhy,
  type MlGate,
} from './motionSuggestion'
import type { MotionCounters } from '../types'

// The rules behind the Security form's motion diagnostics: what the gate's
// counters say to do, and why one recorded episode was kept off the log.

/** The gate as the form's defaults leave it: every class on, a 60% floor. */
const gate = (patch: Partial<MlGate> = {}): MlGate => ({
  minScorePercent: 60,
  classes: { person: true, pets: true, vehicles: true },
  ...patch,
})

const petsOff = { classes: { person: true, pets: false, vehicles: true } }

describe('mlClassOf', () => {
  it('knows every label of the gate’s groups, and each belongs to one', () => {
    const all = Object.values(ML_CLASS_GROUPS).flat()
    for (const [group, labels] of Object.entries(ML_CLASS_GROUPS)) {
      expect(labels.length, `${group} is empty`).toBeGreaterThan(0)
      for (const label of labels) expect(mlClassOf(label), label).toBe(group)
    }
    expect(new Set(all).size).toBe(all.length)
  })

  it('reads a label the way the gate does: case-insensitive, and nothing outside the groups', () => {
    expect(mlClassOf('Person')).toBe('person')
    expect(mlClassOf('FIRE HYDRANT')).toBeNull()
    expect(mlClassOf('chair')).toBeNull()
  })
})

describe('scorePercent', () => {
  it('is the whole percent a score cleared', () => {
    expect(scorePercent(0.44)).toBe(44)
    expect(scorePercent(0.6)).toBe(60)
    expect(scorePercent(1)).toBe(100)
  })

  it('never rounds up to the floor a score fell under, and heals a product that lands a hair under', () => {
    expect(scorePercent(0.5999)).toBe(59)
    expect(scorePercent(0.29)).toBe(29)
  })

  it('stays inside 0..100 whatever the wire carries', () => {
    expect(scorePercent(1.2)).toBe(100)
    expect(scorePercent(-0.1)).toBe(0)
    expect(scorePercent(Number.NaN)).toBe(0)
  })
})

describe('motionSuggestions', () => {
  const counters = (patch: Partial<MotionCounters> = {}): MotionCounters => ({
    sinceMs: 1788825600000,
    episodes: 14,
    gatePassed: 6,
    gateSuppressed: 5,
    gateNoVerdict: 1,
    sessions: 4,
    rebaselines: 2,
    ...patch,
  })

  it('says the missing verdict first, then the suppressions — the two are independent facts', () => {
    expect(motionSuggestions(detectionStatsFixture.motion)).toEqual([
      { kind: 'noVerdict', count: 1 },
      { kind: 'suppressed', count: 5 },
    ])
  })

  it('leads with a missing verdict on its own', () => {
    expect(motionSuggestions(counters({ gateSuppressed: 0 }))).toEqual([{ kind: 'noVerdict', count: 1 }])
  })

  it('says a suppression with nothing let through, and adds no word of health beside one', () => {
    expect(motionSuggestions(counters({ gatePassed: 0, gateNoVerdict: 0 }))).toEqual([{ kind: 'suppressed', count: 5 }])
  })

  it('calls the gate healthy only when it let episodes through and kept nothing back', () => {
    expect(motionSuggestions(counters({ gateSuppressed: 0, gateNoVerdict: 0 }))).toEqual([{ kind: 'healthy', count: 6 }])
  })

  it('has nothing to say until the gate has ruled on an episode, or where no counters are', () => {
    expect(motionSuggestions(counters({ gatePassed: 0, gateSuppressed: 0, gateNoVerdict: 0 }))).toEqual([])
    expect(motionSuggestions(undefined)).toEqual([])
    expect(motionSuggestions(null)).toEqual([])
  })
})

describe('suppressedWhy', () => {
  it('is unknown where the model recognised nothing', () => {
    expect(suppressedWhy({}, gate())).toEqual({ kind: 'unknown' })
    expect(suppressedWhy(undefined, gate())).toEqual({ kind: 'unknown' })
  })

  it('reads the contract fixture’s cat: under the floor', () => {
    expect(suppressedWhy({ cat: 0.44 }, gate())).toEqual({ kind: 'belowFloor', label: 'cat', percent: 44 })
  })

  it('reads a label in no group as such, however well it scored', () => {
    expect(suppressedWhy({ chair: 0.87 }, gate())).toEqual({ kind: 'unclassed', label: 'chair', percent: 87 })
  })

  it('names the switched-off group a good score sat in', () => {
    expect(suppressedWhy({ cat: 0.81 }, gate(petsOff))).toEqual({ kind: 'classOff', label: 'cat', percent: 81, group: 'pets' })
  })

  it('says one the settings have since let through, instead of explaining a miss no longer made', () => {
    expect(suppressedWhy({ cat: 0.44 }, gate({ minScorePercent: 40 }))).toEqual({ kind: 'passesNow', label: 'cat', percent: 44 })
  })

  it('counts a score at the floor as let through, as the gate does', () => {
    expect(suppressedWhy({ cat: 0.6 }, gate()).kind).toBe('passesNow')
    expect(suppressedWhy({ cat: 0.5999 }, gate())).toEqual({ kind: 'belowFloor', label: 'cat', percent: 59 })
  })

  it('lets a gate class explain the entry over a higher score in no group', () => {
    // The chair did not keep the episode off the log — the cat under the floor did.
    expect(suppressedWhy({ chair: 0.9, cat: 0.44 }, gate())).toEqual({ kind: 'belowFloor', label: 'cat', percent: 44 })
  })

  it('speaks for the best of the gate’s classes, and for the group that is switched off', () => {
    expect(suppressedWhy({ cat: 0.1, dog: 0.3 }, gate())).toEqual({ kind: 'belowFloor', label: 'dog', percent: 30 })
    // Switching vehicles on is what would let this one through.
    expect(suppressedWhy({ car: 0.7, cat: 0.3 }, gate({ classes: { person: true, pets: true, vehicles: false } })))
      .toEqual({ kind: 'classOff', label: 'car', percent: 70, group: 'vehicles' })
  })

  it('matches a label case-insensitively, the way the gate does', () => {
    expect(suppressedWhy({ Cat: 0.81 }, gate(petsOff)).kind).toBe('classOff')
  })

  it('reads a score the wire should not carry as nothing scored', () => {
    expect(suppressedWhy({ cat: Number.NaN }, gate())).toEqual({ kind: 'belowFloor', label: 'cat', percent: 0 })
  })
})
