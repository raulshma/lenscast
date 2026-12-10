import type { NightVisionMode } from '../../../../../types'
import { t } from '../../../../../lib/i18n'
import { Panel, Badge } from '../../../ui'
import { SettingItem, useInspectorSection } from '../../../ui/SettingItem'
import { NightVisionField } from './fields'

interface NightVisionPanelProps {
  value: NightVisionMode
  onChange: (mode: NightVisionMode) => void
}

/**
 * Night vision / IR: the segmented mode control is the shared field
 * (builtin variant); the panel keeps only its title and state badge.
 */
export default function NightVisionPanel(props: NightVisionPanelProps) {
  const inspector = useInspectorSection()
  const readOnly = () => inspector?.readOnly() === true

  return (
    <SettingItem id="nightVision.mode">
      <Panel
        title={t('nightvision.title')}
        badge={
          <Badge tone={props.value === 'ON' ? 'accent' : props.value === 'AUTO' ? 'info' : 'neutral'}>
            {props.value === 'ON' ? t('common.active') : props.value === 'AUTO' ? t('common.auto') : t('common.off')}
          </Badge>
        }
      >
        <NightVisionField
          nightVisionValue={() => props.value}
          onNightVisionChange={(mode) => props.onChange(mode)}
          readOnly={readOnly}
          variant="builtin"
        />
      </Panel>
    </SettingItem>
  )
}
