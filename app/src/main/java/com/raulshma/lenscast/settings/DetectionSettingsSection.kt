package com.raulshma.lenscast.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.text.KeyboardActions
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
import com.raulshma.lenscast.R
import com.raulshma.lenscast.capture.MlMotionPolicy
import com.raulshma.lenscast.capture.MotionArmingPolicy
import com.raulshma.lenscast.capture.ml.AudioModelSpec
import com.raulshma.lenscast.capture.ml.DetectionModelSpec
import com.raulshma.lenscast.capture.ml.DownloadedModelStore
import com.raulshma.lenscast.capture.model.SoundClassPolicy
import com.raulshma.lenscast.capture.motion.MotionCounters
import com.raulshma.lenscast.capture.motion.MotionSuggestion
import com.raulshma.lenscast.capture.motion.MotionSuggestionPolicy
import com.raulshma.lenscast.core.StreamDefaults
import com.raulshma.lenscast.core.push.VapidSubjectPolicy
import com.raulshma.lenscast.data.alertQuietHoursEnabledPref
import com.raulshma.lenscast.data.alertQuietHoursEndMinutePref
import com.raulshma.lenscast.data.alertQuietHoursStartMinutePref
import com.raulshma.lenscast.data.backupEnabledPref
import com.raulshma.lenscast.data.backupWebdavUrlPref
import com.raulshma.lenscast.data.backupWebdavUsernamePref
import com.raulshma.lenscast.data.backupWifiOnlyPref
import com.raulshma.lenscast.data.detectionNotificationsEnabledPref
import com.raulshma.lenscast.data.mjpegStaleReapEnabledPref
import com.raulshma.lenscast.data.mlDetectionEnabledPref
import com.raulshma.lenscast.data.mlIncludePersonPref
import com.raulshma.lenscast.data.mlIncludePetsPref
import com.raulshma.lenscast.data.mlIncludeVehiclesPref
import com.raulshma.lenscast.data.mlMinScorePercentPref
import com.raulshma.lenscast.data.motionArmDaysMaskPref
import com.raulshma.lenscast.data.motionArmEndMinutePref
import com.raulshma.lenscast.data.motionArmScheduleEnabledPref
import com.raulshma.lenscast.data.motionArmStartMinutePref
import com.raulshma.lenscast.data.motionCooldownSecondsPref
import com.raulshma.lenscast.data.motionDetectionEnabledPref
import com.raulshma.lenscast.data.motionPostRollSecondsPref
import com.raulshma.lenscast.data.motionPreRollSecondsPref
import com.raulshma.lenscast.data.motionRecordingEnabledPref
import com.raulshma.lenscast.data.motionSensitivityPref
import com.raulshma.lenscast.data.pushEnabledPref
import com.raulshma.lenscast.data.pushVapidSubjectPref
import com.raulshma.lenscast.data.soundAdaptiveNoiseFloorPref
import com.raulshma.lenscast.data.soundClassificationAllowedClassesPref
import com.raulshma.lenscast.data.soundClassificationConfidencePercentPref
import com.raulshma.lenscast.data.soundClassificationEnabledPref
import com.raulshma.lenscast.data.soundCooldownSecondsPref
import com.raulshma.lenscast.data.soundDetectionEnabledPref
import com.raulshma.lenscast.data.soundRecordingEnabledPref
import com.raulshma.lenscast.data.soundThresholdPercentPref
import com.raulshma.lenscast.data.soundTriggerClassesPref
import com.raulshma.lenscast.data.soundTriggerEnabledPref
import com.raulshma.lenscast.data.tamperDetectionEnabledPref
import com.raulshma.lenscast.data.unifiedPushEnabledPref
import com.raulshma.lenscast.data.watchdogCheckIntervalSecondsPref
import com.raulshma.lenscast.data.watchdogEnabledPref
import com.raulshma.lenscast.data.watchdogMaxRetriesPref
import com.raulshma.lenscast.ui.components.DayMaskChips

/**
 * The detection (motion + sound), watchdog, and backup settings sections.
 * Like every settings surface: the screen only writes the store — the
 * Settings Applier applies values to the runtime detectors.
 */
@Composable
fun DetectionSettingsSection(
    source: SettingsSource,
    onOpenEventLog: (() -> Unit)? = null,
    /** The retained unread count for the entry badge; null hides it. */
    unreadEvents: kotlinx.coroutines.flow.StateFlow<Int>? = null,
) {
    val unreadCount by unreadEvents?.collectAsState() ?: remember { mutableStateOf(0) }
    val capabilities = source.capabilities
    val motionDetectionEnabled = source.rememberSetting(motionDetectionEnabledPref)
    val motionSensitivity = source.rememberSetting(motionSensitivityPref)
    val motionRecordingEnabled = source.rememberSetting(motionRecordingEnabledPref)
    val motionPreRoll = source.rememberSetting(motionPreRollSecondsPref)
    val motionPostRoll = source.rememberSetting(motionPostRollSecondsPref)
    val armScheduleEnabled = source.rememberSetting(motionArmScheduleEnabledPref)
    val armStartMinute = source.rememberSetting(motionArmStartMinutePref)
    val armEndMinute = source.rememberSetting(motionArmEndMinutePref)
    val armDaysMask = source.rememberSetting(motionArmDaysMaskPref)
    val soundEnabled = source.rememberSetting(soundDetectionEnabledPref)
    val soundThreshold = source.rememberSetting(soundThresholdPercentPref)
    val soundAdaptiveFloor = source.rememberSetting(soundAdaptiveNoiseFloorPref)
    val soundRecordingEnabled = source.rememberSetting(soundRecordingEnabledPref)
    val soundClassificationEnabled = source.rememberSetting(soundClassificationEnabledPref)
    val soundClassificationConfidence = source.rememberSetting(soundClassificationConfidencePercentPref)
    val soundClassificationAllowed = source.rememberSetting(soundClassificationAllowedClassesPref)
    val soundTriggerEnabled = source.rememberSetting(soundTriggerEnabledPref)
    val soundTriggerClasses = source.rememberSetting(soundTriggerClassesPref)
    val audioModelState by source.audioModelState.collectAsState()
    val motionCooldown = source.rememberSetting(motionCooldownSecondsPref)
    val soundCooldown = source.rememberSetting(soundCooldownSecondsPref)
    val mlEnabled = source.rememberSetting(mlDetectionEnabledPref)
    val mlMinScore = source.rememberSetting(mlMinScorePercentPref)
    val mlPerson = source.rememberSetting(mlIncludePersonPref)
    val mlPets = source.rememberSetting(mlIncludePetsPref)
    val mlVehicles = source.rememberSetting(mlIncludeVehiclesPref)
    val modelState by source.detectionModelState.collectAsState()
    val motionCounters by source.motionCounters.collectAsState()
    val notificationEnabled = source.rememberSetting(detectionNotificationsEnabledPref)
    val quietHoursEnabled = source.rememberSetting(alertQuietHoursEnabledPref)
    val quietHoursStart = source.rememberSetting(alertQuietHoursStartMinutePref)
    val quietHoursEnd = source.rememberSetting(alertQuietHoursEndMinutePref)
    val tamperEnabled = source.rememberSetting(tamperDetectionEnabledPref)
    val pushEnabled = source.rememberSetting(pushEnabledPref)
    val unifiedPushEnabled = source.rememberSetting(unifiedPushEnabledPref)
    val pushVapidSubject = source.rememberSetting(pushVapidSubjectPref)

    SettingsSection(title = stringResource(R.string.detection_section_title)) {
        // Persisted toggles: the screen writes the store, the Settings
        // Applier applies them to the runtime detectors.
        SwitchSetting(
            title = stringResource(R.string.detection_motion),
            checked = motionDetectionEnabled.value,
            onCheckedChange = { motionDetectionEnabled.set(it) }
        )
        if (onOpenEventLog != null) {
            TextButton(onClick = onOpenEventLog) {
                Text(
                    if (unreadCount > 0) {
                        stringResource(R.string.detection_open_event_log_unread, unreadCount)
                    } else {
                        stringResource(R.string.detection_open_event_log)
                    },
                )
            }
        }
        if (motionDetectionEnabled.value) {
            SliderSetting(
                title = stringResource(R.string.detection_motion_sensitivity),
                value = motionSensitivity.value.toFloat(),
                range = StreamDefaultsRange.MOTION_SENSITIVITY,
                onValueChange = { motionSensitivity.set(it.toInt()) }
            )
            SliderSetting(
                title = stringResource(R.string.detection_event_cooldown),
                value = motionCooldown.value.toFloat(),
                range = StreamDefaultsRange.MOTION_COOLDOWN,
                onValueChange = { motionCooldown.set(it.toInt()) }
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
                checked = motionRecordingEnabled.value,
                onCheckedChange = { motionRecordingEnabled.set(it) }
            )
            if (motionRecordingEnabled.value) {
                SliderSetting(
                    title = stringResource(R.string.detection_pre_roll),
                    value = motionPreRoll.value.toFloat(),
                    range = StreamDefaultsRange.MOTION_PRE_ROLL,
                    steps = StreamDefaultsRange.MOTION_PRE_ROLL_STEPS,
                    onValueChange = { motionPreRoll.set(it.toInt()) }
                )
                Text(
                    text = stringResource(R.string.detection_pre_roll_description),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                SliderSetting(
                    title = stringResource(R.string.detection_post_roll),
                    value = motionPostRoll.value.toFloat(),
                    range = StreamDefaultsRange.MOTION_POST_ROLL,
                    onValueChange = { motionPostRoll.set(it.toInt()) }
                )
                Text(
                    text = stringResource(R.string.detection_post_roll_description),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            SwitchSetting(
                title = stringResource(R.string.detection_arm_on_schedule),
                checked = armScheduleEnabled.value,
                onCheckedChange = { armScheduleEnabled.set(it) }
            )
            if (armScheduleEnabled.value) {
                SliderSetting(
                    title = stringResource(R.string.detection_arm_from),
                    value = armStartMinute.value.toFloat(),
                    range = StreamDefaultsRange.MINUTE_OF_DAY,
                    steps = 95,
                    onValueChange = { armStartMinute.set(it.toInt()) }
                )
                SliderSetting(
                    title = stringResource(R.string.detection_arm_until),
                    value = armEndMinute.value.toFloat(),
                    range = StreamDefaultsRange.MINUTE_OF_DAY,
                    steps = 95,
                    onValueChange = { armEndMinute.set(it.toInt()) }
                )
                DayMaskChips(
                    daysMask = armDaysMask.value,
                    onToggleDay = { isoDay ->
                        armDaysMask.set(
                            MotionArmingPolicy.toggleDay(armDaysMask.value, isoDay),
                        )
                    },
                    title = stringResource(R.string.detection_arm_days),
                )
            }
        }
        SwitchSetting(
            title = stringResource(R.string.detection_sound),
            checked = soundEnabled.value,
            onCheckedChange = { soundEnabled.set(it) }
        )
        if (soundEnabled.value) {
            SliderSetting(
                title = stringResource(R.string.detection_sound_threshold),
                value = soundThreshold.value.toFloat(),
                range = StreamDefaultsRange.SOUND_THRESHOLD,
                onValueChange = { soundThreshold.set(it.toInt()) }
            )
            SwitchSetting(
                title = stringResource(R.string.detection_adaptive_noise_floor),
                checked = soundAdaptiveFloor.value,
                onCheckedChange = { soundAdaptiveFloor.set(it) }
            )
            if (soundAdaptiveFloor.value) {
                Text(
                    text = stringResource(R.string.detection_adaptive_noise_floor_description),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            SliderSetting(
                title = stringResource(R.string.detection_event_cooldown),
                value = soundCooldown.value.toFloat(),
                range = StreamDefaultsRange.SOUND_COOLDOWN,
                onValueChange = { soundCooldown.set(it.toInt()) }
            )
            SwitchSetting(
                title = stringResource(R.string.detection_record_on_sound),
                checked = soundRecordingEnabled.value,
                onCheckedChange = { soundRecordingEnabled.set(it) }
            )
            if (soundRecordingEnabled.value) {
                Text(
                    text = stringResource(R.string.detection_record_on_sound_description),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            SwitchSetting(
                title = stringResource(R.string.detection_sound_classification),
                checked = soundClassificationEnabled.value,
                onCheckedChange = { soundClassificationEnabled.set(it) }
            )
            if (soundClassificationEnabled.value) {
                // Annotate-only: the RMS event always fires; classification
                // labels it. Requires Android 7.0+ (API 24), like the ML gate.
                Text(
                    text = stringResource(R.string.detection_sound_classification_description),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                SliderSetting(
                    title = stringResource(R.string.detection_min_confidence),
                    value = soundClassificationConfidence.value.toFloat(),
                    range = StreamDefaultsRange.SOUND_CLASSIFICATION,
                    steps = StreamDefaultsRange.SOUND_CLASSIFICATION_STEPS,
                    onValueChange = { soundClassificationConfidence.set(it.toInt()) }
                )
                SoundClassChips(
                    allowed = soundClassificationAllowed.value,
                    onToggle = { label ->
                        val next = if (label in soundClassificationAllowed.value) {
                            soundClassificationAllowed.value - label
                        } else {
                            soundClassificationAllowed.value + label
                        }
                        // The store's descriptor folds an all-off save back to
                        // the curated default, like the arm-schedule's day mask.
                        soundClassificationAllowed.set(next)
                    }
                )
                // The second decision path: opt-in class triggers. A chosen
                // class at/above the confidence floor fires a detection event
                // of its own — additive to the RMS detector, never a gate on
                // it (the RMS events and their labels are untouched).
                SwitchSetting(
                    title = stringResource(R.string.detection_sound_trigger),
                    checked = soundTriggerEnabled.value,
                    onCheckedChange = { soundTriggerEnabled.set(it) }
                )
                if (soundTriggerEnabled.value) {
                    Text(
                        text = stringResource(R.string.detection_sound_trigger_description),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    SoundTriggerClassChips(
                        selected = soundTriggerClasses.value,
                        onToggle = { label ->
                            val next = if (label in soundTriggerClasses.value) {
                                soundTriggerClasses.value - label
                            } else {
                                soundTriggerClasses.value + label
                            }
                            // Same narrowing convention as the allow-list: an
                            // all-off save folds back to the curated default.
                            soundTriggerClasses.set(next)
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
            checked = notificationEnabled.value,
            onCheckedChange = { notificationEnabled.set(it) }
        )
        if (notificationEnabled.value) {
            SwitchSetting(
                title = stringResource(R.string.detection_quiet_hours),
                checked = quietHoursEnabled.value,
                onCheckedChange = { quietHoursEnabled.set(it) }
            )
            if (quietHoursEnabled.value) {
                Text(
                    text = stringResource(R.string.detection_quiet_hours_description),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                SliderSetting(
                    title = stringResource(R.string.detection_quiet_from),
                    value = quietHoursStart.value.toFloat(),
                    range = StreamDefaultsRange.MINUTE_OF_DAY,
                    steps = 95,
                    onValueChange = { quietHoursStart.set(it.toInt()) }
                )
                SliderSetting(
                    title = stringResource(R.string.detection_quiet_until),
                    value = quietHoursEnd.value.toFloat(),
                    range = StreamDefaultsRange.MINUTE_OF_DAY,
                    steps = 95,
                    onValueChange = { quietHoursEnd.set(it.toInt()) }
                )
            }
        }
        SwitchSetting(
            title = stringResource(R.string.detection_tamper),
            checked = tamperEnabled.value,
            onCheckedChange = { tamperEnabled.set(it) }
        )
        SwitchSetting(
            title = stringResource(R.string.detection_push),
            checked = pushEnabled.value,
            onCheckedChange = { pushEnabled.set(it) }
        )
        if (pushEnabled.value) {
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
            checked = unifiedPushEnabled.value,
            onCheckedChange = { unifiedPushEnabled.set(it) }
        )
        if (unifiedPushEnabled.value) {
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
        if ((pushEnabled.value || unifiedPushEnabled.value) && capabilities.pushVapidSubjectField) {
            // Live RFC 8292 sub check: the field saves per keystroke, and an
            // invalid sub only fails later at dispatch — every push service
            // rejects the JWT outright, so the mistake must be visible here.
            // The subject has no settings-wire carrier, so the field renders
            // only on the local backend (the toggles stay device-side).
            val vapidSubjectUsable = VapidSubjectPolicy.isUsable(pushVapidSubject.value)
            OutlinedTextField(
                value = pushVapidSubject.value,
                onValueChange = { pushVapidSubject.set(it) },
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
            checked = mlEnabled.value,
            // The switch writes by the shared rule (MlMotionPolicy): on with
            // motion off brings motion on with it — motion first, so no
            // write leaves the gate on over a stopped detector (issue #42).
            onCheckedChange = { wanted ->
                if (MlMotionPolicy.bringsMotion(wanted, motionDetectionEnabled.value)) {
                    motionDetectionEnabled.set(true)
                }
                mlEnabled.set(wanted)
            }
        )
        if (mlEnabled.value) {
            // What stands under the switch keys on the gate running, not on
            // the switch: motion off under it leaves it on but inactive, said
            // here with the way back. The model download stays open either
            // way.
            val gateActive = MlMotionPolicy.isActive(mlEnabled.value, motionDetectionEnabled.value)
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
                TextButton(onClick = { motionDetectionEnabled.set(true) }) {
                    Text(stringResource(R.string.detection_ml_turn_motion_on))
                }
            }
            SliderSetting(
                title = stringResource(R.string.detection_min_confidence),
                value = mlMinScore.value.toFloat(),
                range = StreamDefaultsRange.ML_SCORE_PERCENT,
                steps = StreamDefaultsRange.ML_SCORE_STEPS,
                onValueChange = { mlMinScore.set(it.toInt()) },
                enabled = gateActive,
            )
            SwitchSetting(
                title = stringResource(R.string.detection_alert_people),
                checked = mlPerson.value,
                onCheckedChange = { mlPerson.set(it) },
                enabled = gateActive,
            )
            SwitchSetting(
                title = stringResource(R.string.detection_alert_animals),
                checked = mlPets.value,
                onCheckedChange = { mlPets.set(it) },
                enabled = gateActive,
            )
            SwitchSetting(
                title = stringResource(R.string.detection_alert_vehicles),
                checked = mlVehicles.value,
                onCheckedChange = { mlVehicles.set(it) },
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
    val watchdogEnabled = source.rememberSetting(watchdogEnabledPref)
    val mjpegStaleReapEnabled = source.rememberSetting(mjpegStaleReapEnabledPref)
    val maxRetries = source.rememberSetting(watchdogMaxRetriesPref)
    val checkInterval = source.rememberSetting(watchdogCheckIntervalSecondsPref)

    SettingsSection(title = stringResource(R.string.settings_section_watchdog)) {
        SwitchSetting(
            title = stringResource(R.string.settings_watchdog_enable),
            checked = watchdogEnabled.value,
            onCheckedChange = { watchdogEnabled.set(it) }
        )
        SwitchSetting(
            title = stringResource(R.string.settings_mjpeg_reap_enable),
            checked = mjpegStaleReapEnabled.value,
            onCheckedChange = { mjpegStaleReapEnabled.set(it) }
        )
        if (watchdogEnabled.value) {
            SliderSetting(
                title = stringResource(R.string.settings_watchdog_max_retries),
                value = maxRetries.value.toFloat(),
                range = StreamDefaultsRange.WATCHDOG_RETRIES,
                onValueChange = { maxRetries.set(it.toInt()) }
            )
            SliderSetting(
                title = stringResource(R.string.settings_watchdog_interval),
                value = checkInterval.value.toFloat(),
                range = StreamDefaultsRange.WATCHDOG_INTERVAL,
                onValueChange = { checkInterval.set(it.toInt()) }
            )
        }
    }
}

@Composable
fun BackupSettingsSection(source: SettingsSource) {
    val backupEnabled = source.rememberSetting(backupEnabledPref)
    val wifiOnly = source.rememberSetting(backupWifiOnlyPref)
    val url = source.rememberSetting(backupWebdavUrlPref)
    val username = source.rememberSetting(backupWebdavUsernamePref)

    SettingsSection(title = stringResource(R.string.settings_section_backup)) {
        SwitchSetting(
            title = stringResource(R.string.settings_backup_auto_upload),
            checked = backupEnabled.value,
            onCheckedChange = { backupEnabled.set(it) }
        )
        if (backupEnabled.value) {
            // Committed-on-done text fields, mirroring the Security section's
            // password pattern; the password stays write-only.
            OutlinedTextField(
                value = url.value,
                onValueChange = { url.set(it) },
                label = { Text(stringResource(R.string.settings_backup_url)) },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
            )
            Spacer(modifier = Modifier.height(4.dp))
            OutlinedTextField(
                value = username.value,
                onValueChange = { username.set(it) },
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
                checked = wifiOnly.value,
                onCheckedChange = { wifiOnly.set(it) }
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
