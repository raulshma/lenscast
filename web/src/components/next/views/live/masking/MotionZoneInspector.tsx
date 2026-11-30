import type { MotionZone } from '../../../../../types'
import type { ZoneEditSession } from './zoneEditSession'
import ZoneInspector from './ZoneInspector'

export interface MotionZoneInspectorProps {
  /** The mounted editor's controller. */
  session: ZoneEditSession<MotionZone>
}

/**
 * The motion-zone editor's inspector: the one inspector both zone editors
 * share (ZoneInspector.tsx) in the motion kind's words. A motion zone
 * carries nothing a name, an on/off flag and its rectangle, so it adds no
 * field to the shared ones — and the shared inspector leads with the
 * master-switch banner: motion detection is the device's gate, and its
 * action turns it on through the streaming mirror.
 */
export default function MotionZoneInspector(props: MotionZoneInspectorProps) {
  return <ZoneInspector session={props.session} />
}
