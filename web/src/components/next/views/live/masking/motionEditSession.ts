import { motionZoneEditKind } from '../../../../../lib/zoneEditKind'
import type { MotionZone } from '../../../../../types'
import type { NextState } from '../../../NextState'
import {
  createZoneEditSession,
  type ZoneEditSession,
  type ZoneEditSessionOptions,
  type ZoneEditState,
} from './zoneEditSession'

/**
 * The motion-zone editor — the generic zone editor (zoneEditSession.ts)
 * bound to the motion kind, the twin of maskEditSession.ts. It adds no name
 * of its own: the motion inspector reads the master switch as the generic
 * session names it (`masterEnabled`), which for this kind is whether motion
 * detection is on at all.
 */

/** The slice of NextState the editor reads and drives; the app's whole state object satisfies it. */
export type MotionEditState = ZoneEditState

/** The motion session as the motion editor's UI reads it. */
export type MotionEditSession = ZoneEditSession<MotionZone>

/** The editor for one motion edit session. See createZoneEditSession for the contract. */
export function createMotionEditSession(
  state: MotionEditState,
  options: ZoneEditSessionOptions<MotionZone> = {},
): MotionEditSession {
  return createZoneEditSession(state, motionZoneEditKind, options)
}
