import { Show } from 'solid-js'
import type { MaskingType, MaskingZone } from '../../../../../types'
import { MASKING_TYPE_LABELS } from '../../../../../types'
import { API_DEFAULTS } from '../../../../../api/defaults'
import { t } from '../../../../../lib/i18n'
import { Badge, FieldRow, Select, SliderField } from '../../../ui'
import { useInspectorReadOnly } from '../../../ui/SettingItem'
import type { ZoneEditSession } from './zoneEditSession'
import ZoneInspector, { type ZoneDetailsProps } from './ZoneInspector'
import { lateField } from './zoneInspectorFields'

/** Kept as this file's export for the inspector's tests; the constant itself lives in zoneInspectorFields. */
export { FIELD_COMMIT_DELAY_MS } from './zoneInspectorFields'

/** Wire value → i18n key for the masking-type options. */
const MASK_KEYS: Record<MaskingType, string> = {
  BLACKOUT: 'option.mask.blackout',
  PIXELATE: 'option.mask.pixelate',
  BLUR: 'option.mask.blur',
}

/** The type menu, in the panel's order, built on each read so a locale switch reaches it too. */
const typeOptions = () =>
  (Object.keys(MASKING_TYPE_LABELS) as MaskingType[]).map((value) => ({ value, label: t(MASK_KEYS[value]) }))

export interface MaskZoneInspectorProps {
  /** The mounted editor's controller. */
  session: ZoneEditSession<MaskingZone>
}

/**
 * The masking-zone editor's inspector: the one inspector both zone editors
 * share (ZoneInspector.tsx) in the masking kind's words, plus what only a
 * mask carries — the type badge on each list row, and the selected zone's
 * type with the parameter that belongs to it.
 *
 * The type and its strength are what the picture cannot say, so they stay
 * fields here: the type commits on the change, the dragged parameter goes
 * through `lateField`.
 */
export default function MaskZoneInspector(props: MaskZoneInspectorProps) {
  return <ZoneInspector session={props.session} rowBadge={MaskTypeBadge} details={MaskDetails} />
}

/** The zone's type as a reading, not a selection: quiet neutral/cool tags, never the amber of a chosen chip. */
function MaskTypeBadge(props: { zone: MaskingZone }) {
  return (
    <Badge tone={props.zone.type === 'BLACKOUT' ? 'neutral' : 'info'}>
      {t(MASK_KEYS[props.zone.type])}
    </Badge>
  )
}

/** The selected mask's type, and the parameter that belongs to it: one slider is on screen at a time. */
function MaskDetails(props: ZoneDetailsProps<MaskingZone>) {
  const readOnly = useInspectorReadOnly()
  const zone = props.zone
  const pixelSize = lateField(
    () => zone()?.pixelateSize ?? 16,
    (value) => props.updateZone({ pixelateSize: value }),
  )
  const blurRadius = lateField(
    () => zone()?.blurRadius ?? 10,
    (value) => props.updateZone({ blurRadius: Math.round(value) }),
  )

  return (
    <>
      <FieldRow label={t('privacy.maskType')}>
        <Select
          disabled={readOnly()}
          small
          value={zone()?.type}
          options={typeOptions}
          onChange={(value) => props.updateZone({ type: value as MaskingType })}
          ariaLabel={t('privacy.maskType')}
        />
      </FieldRow>

      <Show when={zone()?.type === 'PIXELATE'}>
        <SliderField
          disabled={readOnly()}
          label={t('privacy.pixelSize')}
          display={`${pixelSize.draft()}px`}
          min={API_DEFAULTS.maskingPixelateSizeMin}
          max={API_DEFAULTS.maskingPixelateSizeMax}
          step={1}
          value={pixelSize.draft()}
          onChange={pixelSize.edit}
        />
      </Show>
      <Show when={zone()?.type === 'BLUR'}>
        <SliderField
          disabled={readOnly()}
          label={t('privacy.blurRadius')}
          display={String(Math.round(blurRadius.draft()))}
          min={API_DEFAULTS.maskingBlurRadiusMin}
          max={API_DEFAULTS.maskingBlurRadiusMax}
          step={1}
          value={Math.round(blurRadius.draft())}
          onChange={blurRadius.edit}
        />
      </Show>
    </>
  )
}
