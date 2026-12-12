import { Show } from 'solid-js'
import { createMotionLivePoll } from '../hooks/useMotionLive'
import type { PreviewMedia } from './StreamPreview'
import MotionOverlayLayer from './next/views/live/motion/MotionOverlayLayer'

/**
 * The motion overlay as a picture slot's content: the one wiring behind
 * StreamPreview's `pictureOverlay`, mounted by both shells (issue #42 — the
 * classic dashboard had the switch in its action bar and never the picture,
 * because only the console's host passed the slot). It is the poll of the
 * detector, for exactly as long as [active] holds and no longer, and the
 * layer that draws what the poll reads: the changed cells, the gate's boxes,
 * the readout.
 *
 * `active` is the host's verdict on whether this picture is the one the
 * overlay reads on. The console says so on its Live stage alone — the dock's
 * picture is too small to read, and the monitoring deck takes no overlay at
 * all — so its host passes a memo. The classic shell has one picture, and it
 * is always the stage, so it passes the store's own `motionOverlayShown`.
 *
 * The poll additionally stops while motion detection is off
 * (`detectionOn`, the hosts' settings read): with no detector there is no
 * sample to ask for, and the layer stays up saying exactly that (its stale
 * note) instead of polling a dead detector five times a second. The layer
 * itself still stands for as long as `active` holds.
 */
export default function MotionOverlayPicture(props: {
  active: () => boolean
  media: () => PreviewMedia | undefined
  /** False while motion detection is off: the layer stands, the poll rests. Defaults true. */
  detectionOn?: () => boolean
}) {
  const poll = createMotionLivePoll(() => props.active() && (props.detectionOn?.() ?? true))
  return (
    <Show when={props.active()}>
      <MotionOverlayLayer media={props.media} sample={poll.sample} failing={poll.failing} />
    </Show>
  )
}
