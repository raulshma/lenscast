import classGroupsFixture from '../../contract/ml-classes.json'
import type { MotionCounters } from '../types'

/**
 * What the object-detection gate has been doing with the motion it saw, and
 * what to do about it — read from the two diagnostics the device keeps: the
 * pipeline's own counters (GET /api/detection/stats, `motion`) and the record
 * of episodes the gate suppressed (GET /api/detection/suppressed). Pure
 * arithmetic over the wire shapes and no DOM, so the rules are tested without
 * a panel; the Security form only words the results.
 *
 * The rules are the gate's own (DetectionCoordinator + DetectionClassPolicy on
 * the device): an episode passes on a class of a switched-on group scoring at
 * or above the minimum confidence, and is suppressed when two frames in a row
 * hold nothing of the kind.
 */

/**
 * The gate's class groups — each one switch on the Security form — taken
 * straight from the checked-in contract fixture (web/contract/ml-classes.json).
 * The app's DetectionClassPolicyTest pins that file to the real groups, so
 * the dashboard judges by the gate's own list with no hand copy to rot.
 */
export const ML_CLASS_GROUPS = classGroupsFixture
export type MlClassGroup = keyof typeof ML_CLASS_GROUPS

/** The group a model label belongs to; null for a label the gate never alerts on. */
export function mlClassOf(label: string): MlClassGroup | null {
  const name = label.toLowerCase()
  return (Object.keys(ML_CLASS_GROUPS) as MlClassGroup[]).find((group) => ML_CLASS_GROUPS[group].includes(name)) ?? null
}

/**
 * A 0..1 confidence as the whole percent it truly cleared: floored, never
 * rounded, so a reading never shows a score at the floor it fell under —
 * 0.599 is under a 60% floor, and reads 59. (The epsilon is for a product
 * that lands a hair under its integer: 0.29 × 100 is 28.999…, and reads 29.)
 * A score the wire should not carry reads as nothing scored.
 */
export function scorePercent(score: number): number {
  if (!Number.isFinite(score)) return 0
  return Math.min(100, Math.max(0, Math.floor(score * 100 + 1e-9)))
}

/** One thing the gate's counters say. */
export type MotionSuggestion =
  /** Episodes that went out as alerts with no verdict of the gate's — unchecked. */
  | { kind: 'noVerdict'; count: number }
  /** Episodes the gate kept off the log: two frames with nothing it alerts on scored high enough. */
  | { kind: 'suppressed'; count: number }
  /** The gate ruled and let episodes through. */
  | { kind: 'healthy'; count: number }

/**
 * What the counters say to do, worst first. A missing verdict is the one
 * state that lets alerts out unchecked, so it leads whenever it happened; a
 * suppression is the gate working, and only worth a word when something was
 * in fact kept back — the two are independent and may both be said. With
 * neither, a pass says all is well, and until the gate has ruled on anything
 * (motion off, or a quiet scene since the app started) there is nothing to say.
 */
export function motionSuggestions(counters: MotionCounters | null | undefined): MotionSuggestion[] {
  if (!counters) return []
  const said: MotionSuggestion[] = []
  if (counters.gateNoVerdict > 0) said.push({ kind: 'noVerdict', count: counters.gateNoVerdict })
  if (counters.gateSuppressed > 0) said.push({ kind: 'suppressed', count: counters.gateSuppressed })
  if (said.length === 0 && counters.gatePassed > 0) said.push({ kind: 'healthy', count: counters.gatePassed })
  return said
}

/** The gate's settings as they stand — what a recorded episode is read against. */
export interface MlGate {
  /** The minimum confidence percent a class must score to alert. */
  minScorePercent: number
  /** Which class groups count toward an alert. */
  classes: Record<MlClassGroup, boolean>
}

/** Why the gate kept one recorded episode off the log. */
export type SuppressedWhy =
  /** The model recognised nothing in its last frame. */
  | { kind: 'unknown' }
  /** The best label belongs to no group the gate alerts on, whatever it scored. */
  | { kind: 'unclassed'; label: string; percent: number }
  /** The label's group is switched off. */
  | { kind: 'classOff'; label: string; percent: number; group: MlClassGroup }
  /** The label's group is on, but it scored under the minimum confidence. */
  | { kind: 'belowFloor'; label: string; percent: number }
  /** The settings have moved since: as they stand now, this one would alert. */
  | { kind: 'passesNow'; label: string; percent: number }

/**
 * Why one recorded episode was suppressed, read from what its last frame saw
 * (`labels`, every label with its score, whatever the floor) against the
 * settings as they stand now. The entry does not carry the floor or the
 * groups it was judged by, so one the settings have since let through says so
 * instead of explaining a miss that is no longer being made.
 *
 * The gate's own classes come first: of the labels in a group the best scoring
 * one explains the entry, whatever else the frame held — a chair at 90% does
 * not explain a miss when a cat sits under the floor. Only when no label is
 * in any group does the best of the rest speak.
 */
export function suppressedWhy(labels: Record<string, number> | null | undefined, gate: MlGate): SuppressedWhy {
  const seen = Object.entries(labels ?? {})
    .map(([label, raw]) => ({ label, group: mlClassOf(label), score: Number.isFinite(raw) ? raw : 0 }))
    .sort((a, b) => b.score - a.score)
  const best = seen.find((item) => item.group !== null) ?? seen[0]
  if (!best) return { kind: 'unknown' }
  const percent = scorePercent(best.score)
  if (best.group === null) return { kind: 'unclassed', label: best.label, percent }
  if (!gate.classes[best.group]) return { kind: 'classOff', label: best.label, percent, group: best.group }
  return best.score >= gate.minScorePercent / 100
    ? { kind: 'passesNow', label: best.label, percent }
    : { kind: 'belowFloor', label: best.label, percent }
}
