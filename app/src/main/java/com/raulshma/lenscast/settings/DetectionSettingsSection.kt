package com.raulshma.lenscast.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.text.KeyboardActions
import com.raulshma.lenscast.R
import com.raulshma.lenscast.capture.MlMotionPolicy
import com.raulshma.lenscast.capture.MotionArmingPolicy
import com.raulshma.lenscast.capture.ml.AudioModelSpec
import com.raulshma.lenscast.capture.ml.DetectionModelSpec
import com.raulshma.lenscast.capture.ml.DownloadedModelStore
import com.raulshma.lenscast.capture.motion.MotionCounters
import com.raulshma.lenscast.capture.motion.MotionSuggestion
import com.raulshma.lenscast.capture.motion.MotionSuggestionPolicy
import com.raulshma.lenscast.capture.model.SoundClassPolicy
import com.raulshma.lenscast.core.StreamDefaults
import com.raulshma.lenscast.core.push.VapidSubjectPolicy
import com.raulshma.lenscast.ui.components.DayMaskChips

/**
 * The detection (motion + sound), watchdog, and backup settings sections.
 * Like every settings surface: the screen only writes the store — the
 * Settings Applier applies values to the runtime detectors.
 */
@Composable
fun DetectionSettingsSection(source: SettingsSource, onOpenEventLog: (() -> Unit)? = null) {
    val capabilities by source.capabilities.collectAsState()
    val motionDetectionEnabled by source.motionDetectionEnabled.collectAsState()
    val motionSensitivity by source.motionSensitivityPercent.collectAsState()
    val motionRecordingEnabled by source.motionRecordingEnabled.collectAsState()
    val motionPreRoll by source.motionPreRollSeconds.collectAsState()
    val motionPostRoll by source.motionPostRollSeconds.collectAsState()
    val armScheduleEnabled by source.motionArmScheduleEnabled.collectAsState()
    val armStartMinute by source.motionArmStartMinute.collectAsState()
    val armEndMinute by source.motionArmEndMinute.collectAsState()
    val armDaysMask by source.motionArmDaysMask.collectAsState()
    val soundEnabled by source.soundDetectionEnabled.collectAsState()
    val soundThreshold by source.soundThresholdPercent.collectAsState()
    val soundAdaptiveFloor by source.soundAdaptiveNoiseFloor.collectAsState()
    val soundRecordingEnabled by source.soundRecordingEnabled.collectAsState()
    val soundClassificationEnabled by source.soundClassificationEnabled.collectAsState()
    val soundClassificationConfidence by source.soundClassificationConfidencePercent.collectAsState()
    val soundClassificationAllowed by source.soundClassificationAllowedClasses.collectAsState()
    val soundTriggerEnabled by source.soundTriggerEnabled.collectAsState()
    val soundTriggerClasses by source.soundTriggerClasses.collectAsState()
    val audioModelState by source.audioModelState.collectAsState()
    val motionCooldown by source.motionCooldownSeconds.collectAsState()
    val soundCooldown by source.soundCooldownSeconds.collectAsState()
    val mlEnabled by source.mlDetectionEnabled.collectAsState()
    val mlMinScore by source.mlMinScorePercent.collectAsState()
    val mlPerson by source.mlIncludePerson.collectAsState()
    val mlPets by source.mlIncludePets.collectAsState()
    val mlVehicles by source.mlIncludeVehicles.collectAsState()
    val modelState by source.detectionModelState.collectAsState()
    val motionCounters by source.motionCounters.collectAsState()
    val notificationEnabled by source.detectionNotificationsEnabled.collectAsState()
    val quietHoursEnabled by source.alertQuietHoursEnabled.collectAsState()
    val quietHoursStart by source.alertQuietHoursStartMinute.collectAsState()
    val quietHoursEnd by source.alertQuietHoursEndMinute.collectAsState()
    val tamperEnabled by source.tamperDetectionEnabled.collectAsState()
    val pushEnabled by source.pushEnabled.collectAsState()
    val unifiedPushEnabled by source.unifiedPushEnabled.collectAsState()
    val pushVapidSubject by source.pushVapidSubject.collectAsState()

    SettingsSection(title = stringResource(R.string.detection_section_title)) {
        // Persisted toggles: the screen writes the store, the Settings
        // Applier applies them to the runtime detectors.
        SwitchSetting(
            title = stringResource(R.string.detection_motion),
            checked = motionDetectionEnabled,
            onCheckedChange = { source.updateMotionDetectionEnabled(it) }
        )
        if (onOpenEventLog != null) {
            TextButton(onClick = onOpenEventLog) {
                Text(stringResource(R.string.detection_open_event_log))
            }
        }
        if (motionDetectionEnabled) {
            SliderSetting(
                title = stringResource(R.string.detection_motion_sensitivity),
                value = motionSensitivity.toFloat(),
                range = StreamDefaultsRange.MOTION_SENSITIVITY,
                onValueChange = { source.updateMotionSensitivity(it.toInt()) }
            )
            SliderSetting(
                title = stringResource(R.string.detection_event_cooldown),
                value = motionCooldown.toFloat(),
                range = StreamDefaultsRange.MOTION_COOLDOWN,
                onValueChange = { source.updateMotionCooldownSeconds(it.toInt()) }
            )
            // The cooldown is the quiet time that ends a motion session: the
            // motion inside it is the same event.
            Text(
                text = stringResource(R.string.detection_motion_cooldown_description),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            SwitchSetting(
                title = stringResource(R.string.detection_record_on_motion),
                checked = motionRecordingEnabled,
                onCheckedChange = { source.updateMotionRecordingEnabled(it) }
            )
            if (motionRecordingEnabled) {
                SliderSetting(
                    title = stringResource(R.string.detection_pre_roll),
                    value = motionPreRoll.toFloat(),
                    range = StreamDefaultsRange.MOTION_PRE_ROLL,
                    steps = StreamDefaultsRange.MOTION_PRE_ROLL_STEPS,
                    onValueChange = { source.updateMotionPreRollSeconds(it.toInt()) }
                )
                Text(
                    text = stringResource(R.string.detection_pre_roll_description),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                SliderSetting(
                    title = stringResource(R.string.detection_post_roll),
                    value = motionPostRoll.toFloat(),
                    range = StreamDefaultsRange.MOTION_POST_ROLL,
                    onValueChange = { source.updateMotionPostRollSeconds(it.toInt()) }
                )
                Text(
                    text = stringResource(R.string.detection_post_roll_description),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            SwitchSetting(
                title = stringResource(R.string.detection_arm_on_schedule),
                checked = armScheduleEnabled,
                onCheckedChange = { source.updateMotionArmScheduleEnabled(it) }
            )
            if (armScheduleEnabled) {
                SliderSetting(
                    title = stringResource(R.string.detection_arm_from),
                    value = armStartMinute.toFloat(),
                    range = StreamDefaultsRange.MINUTE_OF_DAY,
                    steps = 95,
                    onValueChange = { source.updateMotionArmStartMinute(it.toInt()) }
                )
                SliderSetting(
                    title = stringResource(R.string.detection_arm_until),
                    value = armEndMinute.toFloat(),
                    range = StreamDefaultsRange.MINUTE_OF_DAY,
                    steps = 95,
                    onValueChange = { source.updateMotionArmEndMinute(it.toInt()) }
                )
                DayMaskChips(
                    daysMask = armDaysMask,
                    onToggleDay = { isoDay ->
                        source.updateMotionArmDaysMask(
                            MotionArmingPolicy.toggleDay(armDaysMask, isoDay),
                        )
                    },
                    title = stringResource(R.string.detection_arm_days),
                )
            }
        }
        SwitchSetting(
            title = stringResource(R.string.detection_sound),
            checked = soundEnabled,
            onCheckedChange = { source.updateSoundDetectionEnabled(it) }
        )
        if (soundEnabled) {
            SliderSetting(
                title = stringResource(R.string.detection_sound_threshold),
                value = soundThreshold.toFloat(),
                range = StreamDefaultsRange.SOUND_THRESHOLD,
                onValueChange = { source.updateSoundThresholdPercent(it.toInt()) }
            )
            SwitchSetting(
                title = stringResource(R.string.detection_adaptive_noise_floor),
                checked = soundAdaptiveFloor,
                onCheckedChange = { source.updateSoundAdaptiveNoiseFloor(it) }
            )
            if (soundAdaptiveFloor) {
                Text(
                    text = stringResource(R.string.detection_adaptive_noise_floor_description),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            SliderSetting(
                title = stringResource(R.string.detection_event_cooldown),
                value = soundCooldown.toFloat(),
                range = StreamDefaultsRange.SOUND_COOLDOWN,
                onValueChange = { source.updateSoundCooldownSeconds(it.toInt()) }
            )
            SwitchSetting(
                title = stringResource(R.string.detection_record_on_sound),
                checked = soundRecordingEnabled,
                onCheckedChange = { source.updateSoundRecordingEnabled(it) }
            )
            if (soundRecordingEnabled) {
                Text(
                    text = stringResource(R.string.detection_record_on_sound_description),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            SwitchSetting(
                title = stringResource(R.string.detection_sound_classification),
                checked = soundClassificationEnabled,
                onCheckedChange = { source.updateSoundClassificationEnabled(it) }
            )
            if (soundClassificationEnabled) {
                // Annotate-only: the RMS event always fires; classification
                // labels it. Requires Android 7.0+ (API 24), like the ML gate.
                Text(
                    text = stringResource(R.string.detection_sound_classification_description),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                SliderSetting(
                    title = stringResource(R.string.detection_min_confidence),
                    value = soundClassificationConfidence.toFloat(),
                    range = StreamDefaultsRange.SOUND_CLASSIFICATION,
                    steps = StreamDefaultsRange.SOUND_CLASSIFICATION_STEPS,
                    onValueChange = { source.updateSoundClassificationConfidencePercent(it.toInt()) }
                )
                SoundClassChips(
                    allowed = soundClassificationAllowed,
                    onToggle = { label ->
                        val next = if (label in soundClassificationAllowed) {
                            soundClassificationAllowed - label
                        } else {
                            soundClassificationAllowed + label
                        }
                        // The store's descriptor folds an all-off save back to
                        // the curated default, like the arm-schedule's day mask.
                        source.updateSoundClassificationAllowedClasses(next)
                    }
                )
                // The second decision path: opt-in class triggers. A chosen
                // class at/above the confidence floor fires a detection event
                // of its own — additive to the RMS detector, never a gate on
                // it (the RMS events and their labels are untouched).
                SwitchSetting(
                    title = stringResource(R.string.detection_sound_trigger),
                    checked = soundTriggerEnabled,
                    onCheckedChange = { source.updateSoundTriggerEnabled(it) }
                )
                if (soundTriggerEnabled) {
                    Text(
                        text = stringResource(R.string.detection_sound_trigger_description),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    SoundTriggerClassChips(
                        selected = soundTriggerClasses,
                        onToggle = { label ->
                            val next = if (label in soundTriggerClasses) {
                                soundTriggerClasses - label
                            } else {
                                soundTriggerClasses + label
                            }
                            // Same narrowing convention as the allow-list: an
                            // all-off save folds back to the curated default.
                            source.updateSoundTriggerClasses(next)
                        }
                    )
                }
                // The YAMNet model ships outside the APK — this row is its only
                // user-facing fetch control (the classifier's feed also
                // auto-requests the download, throttled). No wire carrier for
                // the model state remotely (null = the no-carrier degrade),
                // so the row renders only when the backend can read it.
                audioModelState?.let { state ->
                    AudioModelRow(
                        state = state,
                        onDownload = { source.downloadAudioModel() },
                    )
                }
            }
        }
        SwitchSetting(
            title = stringResource(R.string.detection_local_alerts),
            checked = notificationEnabled,
            onCheckedChange = { source.updateDetectionNotificationsEnabled(it) }
        )
        if (notificationEnabled) {
            SwitchSetting(
                title = stringResource(R.string.detection_quiet_hours),
                checked = quietHoursEnabled,
                onCheckedChange = { source.updateAlertQuietHoursEnabled(it) }
            )
            if (quietHoursEnabled) {
                Text(
                    text = stringResource(R.string.detection_quiet_hours_description),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                SliderSetting(
                    title = stringResource(R.string.detection_quiet_from),
                    value = quietHoursStart.toFloat(),
                    range = StreamDefaultsRange.MINUTE_OF_DAY,
                    steps = 95,
                    onValueChange = { source.updateAlertQuietHoursStartMinute(it.toInt()) }
                )
                SliderSetting(
                    title = stringResource(R.string.detection_quiet_until),
                    value = quietHoursEnd.toFloat(),
                    range = StreamDefaultsRange.MINUTE_OF_DAY,
                    steps = 95,
                    onValueChange = { source.updateAlertQuietHoursEndMinute(it.toInt()) }
                )
            }
        }
        SwitchSetting(
            title = stringResource(R.string.detection_tamper),
            checked = tamperEnabled,
            onCheckedChange = { source.updateTamperDetectionEnabled(it) }
        )
        SwitchSetting(
            title = stringResource(R.string.detection_push),
            checked = pushEnabled,
            onCheckedChange = { source.updatePushEnabled(it) }
        )
        if (pushEnabled) {
            // Web Push pushes to dashboards subscribed through the web UI's
            // Web Push card — the browser's service worker shows the
            // notification even with the tab closed. Subscriptions live
            // there; the phone only carries the master gate, the identity,
            // and the VAPID contact (RFC 8292 sub — device-local by design,
            // it never rides the Web API).
            Text(
                text = stringResource(R.string.detection_push_description),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(4.dp))
        }
        SwitchSetting(
            title = stringResource(R.string.detection_unifiedpush),
            checked = unifiedPushEnabled,
            onCheckedChange = { source.updateUnifiedPushEnabled(it) }
        )
        if (unifiedPushEnabled) {
            // UnifiedPush targets are receiver endpoints registered through
            // /api/push/unifiedpush (the web dashboard's card or a paired
            // Android receiver). The camera is the publisher only — the
            // receiver's distributor delivers the notification.
            Text(
                text = stringResource(R.string.detection_unifiedpush_description),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(4.dp))
        }
        if ((pushEnabled || unifiedPushEnabled) && capabilities.pushVapidSubjectField) {
            // Live RFC 8292 sub check: the field saves per keystroke, and an
            // invalid sub only fails later at dispatch — every push service
            // rejects the JWT outright, so the mistake must be visible here.
            // The subject has no settings-wire carrier, so the field renders
            // only on the local backend (the toggles stay device-side).
            val vapidSubjectUsable = VapidSubjectPolicy.isUsable(pushVapidSubject)
            OutlinedTextField(
                value = pushVapidSubject,
                onValueChange = { source.updatePushVapidSubject(it) },
                label = { Text(stringResource(R.string.detection_push_vapid_subject)) },
                isError = !vapidSubjectUsable,
                supportingText = if (!vapidSubjectUsable) {
                    { Text(stringResource(R.string.detection_push_vapid_subject_invalid)) }
                } else {
                    null
                },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
            )
        }
        SwitchSetting(
            title = stringResource(R.string.detection_ml),
            checked = mlEnabled,
            // The switch writes by the shared rule (MlMotionPolicy): on with
            // motion off brings motion on with it — motion first, so no
            // write leaves the gate on over a stopped detector (issue #42).
            onCheckedChange = { wanted ->
                if (MlMotionPolicy.bringsMotion(wanted, motionDetectionEnabled)) {
                    source.updateMotionDetectionEnabled(true)
                }
                source.updateMlDetectionEnabled(wanted)
            }
        )
        if (mlEnabled) {
            // What stands under the switch keys on the gate running, not on
            // the switch: motion off under it leaves it on but inactive, said
            // here with the way back. The model download stays open either
            // way.
            val gateActive = MlMotionPolicy.isActive(mlEnabled, motionDetectionEnabled)
            if (gateActive) {
                // Applies on top of motion detection: motion still arms the event;
                // the on-device model decides whether it carries an allowed class.
                Text(
                    text = stringResource(R.string.detection_ml_description),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Text(
                    text = stringResource(R.string.detection_ml_inactive),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
                TextButton(onClick = { source.updateMotionDetectionEnabled(true) }) {
                    Text(stringResource(R.string.detection_ml_turn_motion_on))
                }
            }
            SliderSetting(
                title = stringResource(R.string.detection_min_confidence),
                value = mlMinScore.toFloat(),
                range = StreamDefaultsRange.ML_SCORE_PERCENT,
                steps = StreamDefaultsRange.ML_SCORE_STEPS,
                onValueChange = { source.updateMlMinScorePercent(it.toInt()) },
                enabled = gateActive,
            )
            SwitchSetting(
                title = stringResource(R.string.detection_alert_people),
                checked = mlPerson,
                onCheckedChange = { source.updateMlIncludePerson(it) },
                enabled = gateActive,
            )
            SwitchSetting(
                title = stringResource(R.string.detection_alert_animals),
                checked = mlPets,
                onCheckedChange = { source.updateMlIncludePets(it) },
                enabled = gateActive,
            )
            SwitchSetting(
                title = stringResource(R.string.detection_alert_vehicles),
                checked = mlVehicles,
                onCheckedChange = { source.updateMlIncludeVehicles(it) },
                enabled = gateActive,
            )
            // The model ships outside the APK — this row is its only
            // user-facing fetch control (the detection gate also auto-requests
            // the download on the first gated motion event).
            DetectionModelRow(
                state = modelState,
                onDownload = { source.downloadDetectionModel() },
            )
            // What the gate has done with the motion it saw, for the settings
            // that decide it — the same read the web dashboard gives. Nothing
            // to read while the gate is on but inactive.
            if (gateActive) {
                MotionSuggestionRow(counters = motionCounters)
            }
        }
    }
}

/**
 * What the gate has done with the motion it saw since the app started — one
 * short line per thing the counters say, worst first
 * ([MotionSuggestionPolicy]); nothing until the counters land, or on a
 * device whose build predates them.
 */
@Composable
private fun MotionSuggestionRow(counters: MotionCounters?) {
    if (counters == null) return
    val said = MotionSuggestionPolicy.suggest(counters)
    if (said.isEmpty()) {
        Text(
            text = stringResource(R.string.detection_gate_quiet),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        return
    }
    for (suggestion in said) {
        val episodes = pluralStringResource(
            R.plurals.detection_gate_episodes,
            suggestion.count.toInt(),
            suggestion.count.toInt(),
        )
        val unchecked = suggestion is MotionSuggestion.NoVerdict
        Text(
            text = stringResource(
                when (suggestion) {
                    is MotionSuggestion.NoVerdict -> R.string.detection_gate_no_verdict
                    is MotionSuggestion.Suppressed -> R.string.detection_gate_suppressed
                    is MotionSuggestion.Healthy -> R.string.detection_gate_healthy
                },
                episodes,
            ),
            // A missing verdict lets alerts out unchecked — the one of the
            // three that is a fault, and coloured like a failed download.
            color = if (unchecked) {
                MaterialTheme.colorScheme.error
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

/**
 * The display label for one curated YAMNet wire label: a resource map from
 * the exact AudioSet spelling ([SoundClassPolicy.SECURITY_CLASSES] member —
 * the persistence and payload key) onto localized chip text. Anything without
 * a resource falls back to [SoundClassPolicy.humanReadable], so future custom
 * labels still render and the wire set itself stays untouched.
 */
@Composable
private fun soundClassChipLabel(label: String): String = when (label) {
    "Speech" -> stringResource(R.string.sound_class_speech)
    "Shout" -> stringResource(R.string.sound_class_shout)
    "Screaming" -> stringResource(R.string.sound_class_screaming)
    "Yell" -> stringResource(R.string.sound_class_yell)
    "Wail, moan" -> stringResource(R.string.sound_class_wail_moan)
    "Dog" -> stringResource(R.string.sound_class_dog)
    "Bark" -> stringResource(R.string.sound_class_bark)
    "Knock" -> stringResource(R.string.sound_class_knock)
    "Doorbell" -> stringResource(R.string.sound_class_doorbell)
    "Glass" -> stringResource(R.string.sound_class_glass)
    "Shatter" -> stringResource(R.string.sound_class_shatter)
    "Alarm" -> stringResource(R.string.sound_class_alarm)
    "Smoke detector, smoke alarm" -> stringResource(R.string.sound_class_smoke_detector)
    "Fire alarm" -> stringResource(R.string.sound_class_fire_alarm)
    "Siren" -> stringResource(R.string.sound_class_siren)
    "Gunshot, gunfire" -> stringResource(R.string.sound_class_gunshot)
    "Cap gun" -> stringResource(R.string.sound_class_cap_gun)
    "Engine starting" -> stringResource(R.string.sound_class_engine_starting)
    else -> SoundClassPolicy.humanReadable(label)
}

/**
 * The sound-classification allow-list chips: one per curated YAMNet class
 * ([SoundClassPolicy.SECURITY_CLASSES] order), selected when persisted. The
 * descriptor folds an all-off save back to the curated default, so the chips
 * narrow, never disarm. Chip text routes through [soundClassChipLabel] —
 * the toggled/report value is always the wire label, never the display.
 */
@Composable
private fun SoundClassChips(allowed: Set<String>, onToggle: (label: String) -> Unit) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = stringResource(R.string.detection_sound_classes),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
        // The curated list is long (18 chips); three per row keeps the section
        // scannable without a second layout dependency.
        SoundClassPolicy.SECURITY_CLASSES.chunked(StreamDefaultsRange.SOUND_CHIPS_PER_ROW).forEach { rowClasses ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                rowClasses.forEach { label ->
                    FilterChip(
                        label = soundClassChipLabel(label),
                        selected = label in allowed,
                        onClick = { onToggle(label) }
                    )
                }
            }
        }
    }
}

/**
 * The sound-trigger chips: one per curated trigger class
 * ([SoundClassPolicy.TRIGGER_CLASSES] order), selected when persisted. The
 * store's descriptor folds an all-off save back to the curated default, so
 * the chips narrow, never disarm. Chip text routes through
 * [soundClassChipLabel] — the toggled/persisted value is the wire label.
 */
@Composable
private fun SoundTriggerClassChips(selected: Set<String>, onToggle: (label: String) -> Unit) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = stringResource(R.string.detection_sound_trigger_classes),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
        SoundClassPolicy.TRIGGER_CLASSES.chunked(StreamDefaultsRange.SOUND_CHIPS_PER_ROW).forEach { rowClasses ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                rowClasses.forEach { label ->
                    FilterChip(
                        label = soundClassChipLabel(label),
                        selected = label in selected,
                        onClick = { onToggle(label) }
                    )
                }
            }
        }
    }
}

/**
 * The on-demand YAMNet model's status row — the audio twin of
 * [DetectionModelRow]: download when missing, progress while fetching, the
 * reason + retry after a failure. Pure echo of [DownloadedModelStore.State].
 */
@Composable
private fun AudioModelRow(state: DownloadedModelStore.State, onDownload: () -> Unit) {
    Spacer(modifier = Modifier.height(4.dp))
    when (state) {
        is DownloadedModelStore.State.NotDownloaded -> {
            Text(
                text = stringResource(R.string.detection_audio_model_not_downloaded, AudioModelSpec.displaySizeMb),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedButton(onClick = onDownload) {
                Text(stringResource(R.string.detection_model_download))
            }
        }
        is DownloadedModelStore.State.Downloading -> {
            Text(
                text = stringResource(R.string.detection_audio_model_downloading),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (state.progress >= 0f) {
                LinearProgressIndicator(progress = { state.progress })
            } else {
                LinearProgressIndicator()
            }
        }
        is DownloadedModelStore.State.Ready -> Text(
            text = stringResource(R.string.detection_audio_model_ready, AudioModelSpec.displaySizeMb),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        is DownloadedModelStore.State.Failed -> {
            Text(
                text = stringResource(R.string.detection_audio_model_failed, state.reason),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
            OutlinedButton(onClick = onDownload) {
                Text(stringResource(R.string.detection_model_retry))
            }
        }
    }
    Spacer(modifier = Modifier.height(4.dp))
}

/**
 * The on-demand detection model's status row: download when missing, progress
 * while fetching, the reason + retry after a failure. Pure echo of
 * [DownloadedModelStore.State] — the store stays the single owner of the file.
 */
@Composable
private fun DetectionModelRow(state: DownloadedModelStore.State, onDownload: () -> Unit) {
    Spacer(modifier = Modifier.height(4.dp))
    when (state) {
        is DownloadedModelStore.State.NotDownloaded -> {
            Text(
                text = stringResource(R.string.detection_ml_model_not_downloaded, DetectionModelSpec.displaySizeMb),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedButton(onClick = onDownload) {
                Text(stringResource(R.string.detection_model_download))
            }
        }
        is DownloadedModelStore.State.Downloading -> {
            Text(
                text = stringResource(R.string.detection_ml_model_downloading),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (state.progress >= 0f) {
                LinearProgressIndicator(progress = { state.progress })
            } else {
                LinearProgressIndicator()
            }
        }
        is DownloadedModelStore.State.Ready -> Text(
            text = stringResource(R.string.detection_ml_model_ready, DetectionModelSpec.displaySizeMb),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        is DownloadedModelStore.State.Failed -> {
            Text(
                text = stringResource(R.string.detection_ml_model_failed, state.reason),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
            OutlinedButton(onClick = onDownload) {
                Text(stringResource(R.string.detection_model_retry))
            }
        }
    }
    Spacer(modifier = Modifier.height(4.dp))
}

@Composable
fun WatchdogSettingsSection(source: SettingsSource) {
    val watchdogEnabled by source.watchdogEnabled.collectAsState()
    val mjpegStaleReapEnabled by source.mjpegStaleReapEnabled.collectAsState()
    val maxRetries by source.watchdogMaxRetries.collectAsState()
    val checkInterval by source.watchdogCheckIntervalSeconds.collectAsState()

    SettingsSection(title = stringResource(R.string.settings_section_watchdog)) {
        SwitchSetting(
            title = stringResource(R.string.settings_watchdog_enable),
            checked = watchdogEnabled,
            onCheckedChange = { source.updateWatchdogEnabled(it) }
        )
        SwitchSetting(
            title = stringResource(R.string.settings_mjpeg_reap_enable),
            checked = mjpegStaleReapEnabled,
            onCheckedChange = { source.updateMjpegStaleReapEnabled(it) }
        )
        if (watchdogEnabled) {
            SliderSetting(
                title = stringResource(R.string.settings_watchdog_max_retries),
                value = maxRetries.toFloat(),
                range = StreamDefaultsRange.WATCHDOG_RETRIES,
                onValueChange = { source.updateWatchdogMaxRetries(it.toInt()) }
            )
            SliderSetting(
                title = stringResource(R.string.settings_watchdog_interval),
                value = checkInterval.toFloat(),
                range = StreamDefaultsRange.WATCHDOG_INTERVAL,
                onValueChange = { source.updateWatchdogCheckIntervalSeconds(it.toInt()) }
            )
        }
    }
}

@Composable
fun BackupSettingsSection(source: SettingsSource) {
    val backupEnabled by source.backupEnabled.collectAsState()
    val wifiOnly by source.backupWifiOnly.collectAsState()
    val url by source.backupWebdavUrl.collectAsState()
    val username by source.backupWebdavUsername.collectAsState()

    SettingsSection(title = stringResource(R.string.settings_section_backup)) {
        SwitchSetting(
            title = stringResource(R.string.settings_backup_auto_upload),
            checked = backupEnabled,
            onCheckedChange = { source.updateBackupEnabled(it) }
        )
        if (backupEnabled) {
            // Committed-on-done text fields, mirroring the Security section's
            // password pattern; the password stays write-only.
            OutlinedTextField(
                value = url,
                onValueChange = { source.updateBackupWebdavUrl(it) },
                label = { Text(stringResource(R.string.settings_backup_url)) },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
            )
            Spacer(modifier = Modifier.height(4.dp))
            OutlinedTextField(
                value = username,
                onValueChange = { source.updateBackupWebdavUsername(it) },
                label = { Text(stringResource(R.string.settings_username)) },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
            )
            Spacer(modifier = Modifier.height(4.dp))
            var passwordText by remember { mutableStateOf("") }
            OutlinedTextField(
                value = passwordText,
                onValueChange = { passwordText = it },
                label = { Text(stringResource(R.string.settings_backup_password)) },
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                keyboardActions = KeyboardActions(
                    onDone = {
                        if (passwordText.isNotEmpty()) {
                            source.updateBackupWebdavPassword(passwordText)
                            passwordText = ""
                        }
                    }
                ),
            )
            SwitchSetting(
                title = stringResource(R.string.settings_backup_wifi_only),
                checked = wifiOnly,
                onCheckedChange = { source.updateBackupWifiOnly(it) }
            )
        }
        Spacer(modifier = Modifier.height(4.dp))
    }
}

/** Slider ranges for the detection/watchdog surfaces, derived from [StreamDefaults] bounds. */
internal object StreamDefaultsRange {
    val MOTION_SENSITIVITY =
        StreamDefaults.MOTION_SENSITIVITY_MIN.toFloat()..StreamDefaults.MOTION_SENSITIVITY_MAX.toFloat()
    val MOTION_POST_ROLL =
        StreamDefaults.MOTION_POST_ROLL_MIN_SECONDS.toFloat()..StreamDefaults.MOTION_POST_ROLL_MAX_SECONDS.toFloat()
    val MOTION_PRE_ROLL =
        StreamDefaults.MOTION_PRE_ROLL_MIN_SECONDS.toFloat()..StreamDefaults.MOTION_PRE_ROLL_MAX_SECONDS.toFloat()
    val MOTION_PRE_ROLL_STEPS =
        (StreamDefaults.MOTION_PRE_ROLL_MAX_SECONDS - StreamDefaults.MOTION_PRE_ROLL_MIN_SECONDS) - 1
    val MINUTE_OF_DAY = 0f..(StreamDefaults.MINUTES_PER_DAY - 1).toFloat()
    val SOUND_THRESHOLD =
        StreamDefaults.SOUND_THRESHOLD_MIN.toFloat()..StreamDefaults.SOUND_THRESHOLD_MAX.toFloat()
    val WATCHDOG_RETRIES =
        StreamDefaults.WATCHDOG_MAX_RETRIES_MIN.toFloat()..StreamDefaults.WATCHDOG_MAX_RETRIES_MAX.toFloat()
    val WATCHDOG_INTERVAL =
        StreamDefaults.WATCHDOG_CHECK_INTERVAL_MIN_SECONDS.toFloat()..StreamDefaults.WATCHDOG_CHECK_INTERVAL_MAX_SECONDS.toFloat()
    val ML_SCORE_PERCENT =
        StreamDefaults.ML_SCORE_MIN_PERCENT.toFloat()..StreamDefaults.ML_SCORE_MAX_PERCENT.toFloat()
    val SOUND_CLASSIFICATION =
        StreamDefaults.SOUND_CLASSIFICATION_MIN_PERCENT.toFloat()..
            StreamDefaults.SOUND_CLASSIFICATION_MAX_PERCENT.toFloat()
    val CONTINUOUS_SEGMENT_MINUTES =
        StreamDefaults.CONTINUOUS_SEGMENT_MIN_MINUTES.toFloat()..StreamDefaults.CONTINUOUS_SEGMENT_MAX_MINUTES.toFloat()
    val MOTION_COOLDOWN =
        StreamDefaults.MOTION_COOLDOWN_MIN_SECONDS.toFloat()..StreamDefaults.MOTION_COOLDOWN_MAX_SECONDS.toFloat()
    val SOUND_COOLDOWN =
        StreamDefaults.SOUND_COOLDOWN_MIN_SECONDS.toFloat()..StreamDefaults.SOUND_COOLDOWN_MAX_SECONDS.toFloat()
    // HLS DVR window: 0 (live) .. 120 segments, 10-segment steps.
    val HLS_DVR_SEGMENTS =
        0f..StreamDefaults.HLS_DVR_SEGMENTS_MAX.toFloat()
    val HLS_DVR_STEPS = StreamDefaults.HLS_DVR_SEGMENTS_MAX / 10 - 1

    // Material3 `steps` counts the discrete points BETWEEN the endpoints, so
    // a 5-unit slider step is (span / 5) - 1.
    val ML_SCORE_STEPS = (StreamDefaults.ML_SCORE_MAX_PERCENT - StreamDefaults.ML_SCORE_MIN_PERCENT) / 5 - 1
    val CONTINUOUS_SEGMENT_STEPS =
        (StreamDefaults.CONTINUOUS_SEGMENT_MAX_MINUTES - StreamDefaults.CONTINUOUS_SEGMENT_MIN_MINUTES) / 5 - 1

    // Same 5-unit step as the ML score slider (same 10..95 span).
    val SOUND_CLASSIFICATION_STEPS =
        (StreamDefaults.SOUND_CLASSIFICATION_MAX_PERCENT - StreamDefaults.SOUND_CLASSIFICATION_MIN_PERCENT) / 5 - 1

    /** How many allow-list chips render per row in the sound-classification section. */
    const val SOUND_CHIPS_PER_ROW = 3

    // Storage quota steps in 100 MB increments across the persisted span.
    val STORAGE_QUOTA_STEPS =
        (StreamDefaults.STORAGE_QUOTA_MB_MAX - StreamDefaults.STORAGE_QUOTA_MB_MIN) / 100 - 1
}
