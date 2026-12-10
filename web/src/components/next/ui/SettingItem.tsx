import { createContext, useContext, Show, type Accessor, type JSX } from 'solid-js'

export interface InspectorSectionContextValue {
  hiddenItems: Accessor<readonly string[]>
  readOnly: Accessor<boolean>
  title?: Accessor<string>
  headerActions?: JSX.Element
  allHidden?: Accessor<boolean>
  emptyState?: JSX.Element
}

export const InspectorSectionContext = createContext<InspectorSectionContextValue>()

export function useInspectorSection(): InspectorSectionContextValue | undefined {
  return useContext(InspectorSectionContext)
}

/**
 * The one spelling of the viewer read-only verdict: an explicit extra
 * accessor (a panel's `readOnly` prop, or a state's `isViewer`) OR the
 * inspector section context. Either source alone gates — a panel mounted
 * with only a prop, or only inside a frame, is still read-only.
 *
 * Returns an accessor, never a snapshot: every call re-reads both sources,
 * so effects and disabled bindings stay reactive to either signal. Pass
 * the accessor itself (`props.readOnly`), not its current value.
 */
export function useInspectorReadOnly(extraReadOnly?: Accessor<boolean>): Accessor<boolean> {
  const inspector = useInspectorSection()
  return () => extraReadOnly?.() === true || inspector?.readOnly() === true
}

/**
 * One writer under the read-only verdict: `guarded` forwards every
 * argument to the current writer while writable and no-ops while
 * read-only (the `useInspectorReadOnly` verdict, plus the optional
 * extra accessor). An absent writer is a no-op rather than a throw.
 * `readOnly` rides along so a panel takes the verdict and its guard
 * in one call.
 *
 * The writer arrives as an accessor (`() => props.xxx`), resolved at
 * call time — never as the prop's mount-time value. Solid may replace
 * a prop closure after mount, and a value snapshot would keep calling
 * the stale writer; the accessor re-reads the props object on every
 * guarded call, exactly like the verdict re-reads its signals.
 *
 * This is the one spelling for a panel's own direct writes — camera
 * patches, a streaming `onUpdate`, whole-config setters, a lens pick.
 * Registry field writes are the exception: `cards/fields.tsx`'s
 * `useFields` guards those itself (`cameraDisabled()` /
 * `streamingDisabled()`, hydration block included) over the `readOnly`
 * prop the panel hands it, so a panel whose writes all flow through
 * the fields passes its writer through raw and takes only the verdict
 * for `readOnly` — one guard layer per write path, never two.
 * Per-action distinctions (a clear gated while a refresh is not) stay
 * in the panel either way: guard the gated actions, call the rest.
 */
export function useGuardedWriter<A extends unknown[]>(
  writer: Accessor<((...args: A) => void) | undefined>,
  extraReadOnly?: Accessor<boolean>,
): {
  readOnly: Accessor<boolean>
  guarded: (...args: A) => void
} {
  const readOnly = useInspectorReadOnly(extraReadOnly)
  const guarded = (...args: A) => {
    if (!readOnly()) writer()?.(...args)
  }
  return { readOnly, guarded }
}

/**
 * The streaming-config writers most panels guard with the read-only
 * verdict: `save` (immediate) and `saveDebounced` (while typing), each
 * a no-op while read-only. A panel with only one writer destructures
 * only that one; a missing writer underneath is a no-op rather than a
 * throw. A thin named-pair adapter over `useGuardedWriter`: both
 * writers take the same `extraReadOnly` verdict directly (never the
 * first writer's derived `readOnly` accessor chained into the second),
 * and each writer accessor re-reads the props object at call time, so
 * a replaced prop closure is never called stale.
 */
export function useGuardedStreamingSave<Patch>(
  props: {
    updateStreamingAndSave?: (patch: Patch) => void
    updateStreamingDebounced?: (patch: Patch) => void
  },
  extraReadOnly?: Accessor<boolean>,
): {
  readOnly: Accessor<boolean>
  save: (patch: Patch) => void
  saveDebounced: (patch: Patch) => void
} {
  const { readOnly, guarded: save } = useGuardedWriter<[Patch]>(
    () => props.updateStreamingAndSave,
    extraReadOnly,
  )
  const { guarded: saveDebounced } = useGuardedWriter<[Patch]>(
    () => props.updateStreamingDebounced,
    extraReadOnly,
  )
  return { readOnly, save, saveDebounced }
}

/**
 * One row of a configurable section. In the inspector a placement can hide
 * it by id; in a rack (no provider) it always shows.
 *
 * Both paths go through the [Show]. A bare `return props.children` looks
 * like the cheap equivalent outside the inspector, but Solid runs every
 * component body untracked (`createComponent`), so that read evaluates the
 * children exactly once with no subscriber — and a conditional written
 * directly under a SettingItem froze on its mount-time branch while the
 * components nested deeper inside kept reacting (issue #32: the recording
 * verb never flipped to Stop in the capture rack).
 */
export function SettingItem(props: { id: string; children: JSX.Element }) {
  const context = useInspectorSection()
  return (
    <Show when={!context || !context.hiddenItems().includes(props.id)} fallback={null}>
      {props.children}
    </Show>
  )
}
