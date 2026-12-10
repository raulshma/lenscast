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
 * The streaming-config writers most panels guard with the read-only
 * verdict: `save` (immediate) and `saveDebounced` (while typing), each a
 * no-op while read-only. A panel with only one writer destructures only
 * that one; a missing writer underneath is a no-op rather than a throw.
 * Panels whose writes are not this pair (camera patches, whole-config
 * setters, whole-document factories) keep their own guarded writers and
 * take only `useInspectorReadOnly` — per-action distinctions (a clear
 * gated while a refresh is not) stay in the panel either way.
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
  const readOnly = useInspectorReadOnly(extraReadOnly)
  const save = (patch: Patch) => {
    if (!readOnly()) props.updateStreamingAndSave?.(patch)
  }
  const saveDebounced = (patch: Patch) => {
    if (!readOnly()) props.updateStreamingDebounced?.(patch)
  }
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
