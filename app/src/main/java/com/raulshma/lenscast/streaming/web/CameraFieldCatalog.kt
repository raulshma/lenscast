package com.raulshma.lenscast.streaming.web

import com.raulshma.lenscast.camera.CameraSettingsEditor
import com.raulshma.lenscast.camera.model.CameraSettings
import com.raulshma.lenscast.camera.model.FocusMode
import com.raulshma.lenscast.camera.model.HdrMode
import com.raulshma.lenscast.camera.model.NightVisionMode
import com.raulshma.lenscast.camera.model.Resolution
import com.raulshma.lenscast.camera.model.WhiteBalance
import com.raulshma.lenscast.core.AppJson
import com.raulshma.lenscast.core.parseEnum
import com.raulshma.lenscast.streaming.model.CameraSettingsDto

/**
 * The camera settings section's field catalog — the ONE home of the
 * wire↔domain mapping the section's GET decode and PUT rebuild both derive
 * from (the catalog-carried precedent:
 * [StreamingFieldCatalog]). Each of the DTO's sixteen fields is declared
 * once as a [Convention] entry carrying its wire key, its domain field, its
 * DTO accessor and its per-field convention; [decode] folds the entries
 * into a JSON-ready wire tree and runs it through the production
 * [CameraSettingsDto] adapter (the exact machinery `mergeSection` uses on
 * every PUT), and [rebuild] folds the entries over the STORED
 * [CameraSettings] the PUT read, so omitted-or-unparseable fields keep
 * their stored values and only sent fields move.
 *
 * Clamp ownership: the numeric range bounds and the nullable-positive rule
 * (iso/exposureTime ≤ 0 means auto) live in the Settings Store's
 * `encodeCameraSettings` — the saver is the one clamp home, so the in-app
 * editor, the automation merges and this rebuild all persist through the
 * same coercion. The bracketed entries below therefore copy the presented
 * value raw (post shape conversion); the descriptor coerces it on save.
 * The one deliberate exception is [ExposureCompensation]: its ±12 clamp
 * stays at this web boundary, because the in-app quick-setting slider
 * spans the DEVICE's live AE-compensation range verbatim — persisted
 * uncapped by the store, clamped to the live range by the Camera Control
 * Plan at apply — so a store-side ±12 would silently destroy a wider
 * device's legitimate in-app choice. (Web PUT behavior is byte-identical
 * to the hand-written ladder this catalog replaced.)
 *
 * The torch pair is an explicit catalog EXCLUSION ([excludedDomainFields]),
 * not an oversight: the DTO carries no torch fields by design (GET cannot
 * present them, PUT cannot change them), so there is no wire key an entry
 * could own. [rebuild] starts from the stored document, so the pair
 * carries over verbatim; converging it to the live LED fact is
 * CameraService.applySettings' job, the single owner (issue #16).
 *
 * A new camera field is one entry here (plus its DTO field): the
 * completeness gate ([CameraFieldCatalogTest]) derives the DTO wire key
 * set from the adapter and asserts the catalog covers it both directions,
 * and derives the domain field set from [CameraSettings] itself, so a
 * field added on either side without an entry — or without a declared
 * exclusion — fails a JVM test instead of silently never persisting.
 */
internal object CameraFieldCatalog {

    private val dtoAdapter = AppJson.moshi.adapter(CameraSettingsDto::class.java)

    /**
     * Domain fields with NO wire entry, each with its reason in the class
     * KDoc (the torch pair: no wire keys exist, and the stored pair carries
     * over a rebuild verbatim). The completeness gate asserts
     * entries' domain fields + this set == [CameraSettings]' field set.
     */
    internal val excludedDomainFields: Set<String> = setOf("torchEnabled", "torchStrength")

    /**
     * One field's crossing convention: the wire key and domain field it
     * owns, how it decodes out of the stored document into JSON-ready wire
     * values, and how the merged DTO's presented value rebuilds onto the
     * stored base. The runners below fold these generically — no per-field
     * ladder lives outside the entry. [decode]'s map keys must equal
     * {wireKey} (the gate pins it).
     */
    internal sealed interface Convention {
        val wireKey: String
        val domainField: String
        fun decode(settings: CameraSettings): Map<String, Any?>
        fun rebuild(dto: CameraSettingsDto, current: CameraSettings): CameraSettings
    }

    /**
     * Exposure compensation: the web boundary's ±12 clamp (the
     * CameraSettings persistence bounds), declared here rather than in the
     * store encode — see the class KDoc for the device-range reason. The
     * in-app writers bypass this entry entirely and persist the device's
     * live range verbatim. The web client mirrors this bound: `fields.tsx`'s
     * `ExposureCompensationField` offers the intersection of the device's
     * published `exposureCompensationRange` with ±12 (fallback ±12), until
     * this server bound widens — so every value the slider offers persists.
     */
    internal data class ExposureCompensation(
        override val wireKey: String,
        override val domainField: String,
        val decodeValue: (CameraSettings) -> Int,
        val accessor: (CameraSettingsDto) -> Int,
        val apply: (CameraSettings, Int) -> CameraSettings,
    ) : Convention {
        override fun decode(settings: CameraSettings) = mapOf(wireKey to decodeValue(settings))
        override fun rebuild(dto: CameraSettingsDto, current: CameraSettings) = apply(
            current,
            accessor(dto).coerceIn(
                CameraSettings.EXPOSURE_COMPENSATION_MIN,
                CameraSettings.EXPOSURE_COMPENSATION_MAX,
            ),
        )
    }

    /**
     * A nullable manual axis (iso / exposureTime): decode renders the
     * stored value (null = auto, the driver-default sentinel), rebuild
     * copies the presented value raw — including an explicit JSON null,
     * which resets the axis to auto. The positive-half of the rule (a
     * non-positive manual value persists as auto, never a stored manual
     * zero) is the store encode's clamp, not this entry's.
     */
    internal data class NullablePositive<T>(
        override val wireKey: String,
        override val domainField: String,
        val decodeValue: (CameraSettings) -> T?,
        val accessor: (CameraSettingsDto) -> T?,
        val apply: (CameraSettings, T?) -> CameraSettings,
    ) : Convention {
        override fun decode(settings: CameraSettings) = mapOf(wireKey to decodeValue(settings))
        override fun rebuild(dto: CameraSettingsDto, current: CameraSettings) = apply(current, accessor(dto))
    }

    /**
     * A tolerant enum: decode renders the stored constant's name, rebuild
     * parses the presented name with the STORED value as the fallback — an
     * absent, blank or unknown wire name keeps the stored setting instead
     * of resetting it to a DTO default (the hand ladder's `parseEnum`
     * fallbacks, one home now).
     */
    internal data class EnumFallback<E : Enum<E>>(
        override val wireKey: String,
        override val domainField: String,
        val decodeValue: (CameraSettings) -> E,
        val accessor: (CameraSettingsDto) -> String,
        val apply: (CameraSettings, E) -> CameraSettings,
        /** The tolerant parse (entries supply `parseEnum` at their concrete type). */
        val parse: (String?, E) -> E,
    ) : Convention {
        override fun decode(settings: CameraSettings) = mapOf(wireKey to decodeValue(settings).name)
        override fun rebuild(dto: CameraSettingsDto, current: CameraSettings) =
            apply(current, parse(accessor(dto), decodeValue(current)))
    }

    /**
     * A nullable clamped float (focusDistance): decode renders the stored
     * value as a Double (the wire tree's number shape; the adapter narrows
     * it back), rebuild copies the presented value raw — the store encode
     * clamps it into the persistence span on save.
     */
    internal data class ClampedNullableFloat(
        override val wireKey: String,
        override val domainField: String,
        val decodeValue: (CameraSettings) -> Float?,
        val accessor: (CameraSettingsDto) -> Float?,
        val apply: (CameraSettings, Float?) -> CameraSettings,
    ) : Convention {
        override fun decode(settings: CameraSettings) = mapOf(wireKey to decodeValue(settings)?.toDouble())
        override fun rebuild(dto: CameraSettingsDto, current: CameraSettings) = apply(current, accessor(dto))
    }

    /**
     * A nullable clamped int (colorTemperature): as [ClampedNullableFloat]
     * for ints — rebuild copies raw, the store encode clamps into the
     * persistence span (COLOR_TEMPERATURE_MIN..MAX) on save.
     */
    internal data class ClampedNullableInt(
        override val wireKey: String,
        override val domainField: String,
        val decodeValue: (CameraSettings) -> Int?,
        val accessor: (CameraSettingsDto) -> Int?,
        val apply: (CameraSettings, Int?) -> CameraSettings,
    ) : Convention {
        override fun decode(settings: CameraSettings) = mapOf(wireKey to decodeValue(settings))
        override fun rebuild(dto: CameraSettingsDto, current: CameraSettings) = apply(current, accessor(dto))
    }

    /**
     * A clamped float (zoomRatio): the wire carries a Double, the domain a
     * Float — decode widens, rebuild narrows (the hand ladder's
     * `toFloat()`), and the store encode clamps the narrowed value into
     * ZOOM_RATIO_MIN..MAX on save.
     */
    internal data class ClampedFloat(
        override val wireKey: String,
        override val domainField: String,
        val decodeValue: (CameraSettings) -> Double,
        val accessor: (CameraSettingsDto) -> Float,
        val apply: (CameraSettings, Float) -> CameraSettings,
    ) : Convention {
        override fun decode(settings: CameraSettings) = mapOf(wireKey to decodeValue(settings))
        override fun rebuild(dto: CameraSettingsDto, current: CameraSettings) = apply(current, accessor(dto))
    }

    /**
     * A clamped int (frameRate): rebuild copies raw; the store encode
     * clamps into FRAME_RATE_MIN..MAX on save.
     */
    internal data class ClampedInt(
        override val wireKey: String,
        override val domainField: String,
        val decodeValue: (CameraSettings) -> Int,
        val accessor: (CameraSettingsDto) -> Int,
        val apply: (CameraSettings, Int) -> CameraSettings,
    ) : Convention {
        override fun decode(settings: CameraSettings) = mapOf(wireKey to decodeValue(settings))
        override fun rebuild(dto: CameraSettingsDto, current: CameraSettings) = apply(current, accessor(dto))
    }

    /**
     * A plain boolean copy (stabilization / orientationLocked): decode
     * renders the stored flag, rebuild writes the presented flag verbatim.
     * No convention hides here — the merged DTO already carries the stored
     * value for an omitted key ([mergeSection] in the handler).
     */
    internal data class PlainBool(
        override val wireKey: String,
        override val domainField: String,
        val decodeValue: (CameraSettings) -> Boolean,
        val accessor: (CameraSettingsDto) -> Boolean,
        val apply: (CameraSettings, Boolean) -> CameraSettings,
    ) : Convention {
        override fun decode(settings: CameraSettings) = mapOf(wireKey to decodeValue(settings))
        override fun rebuild(dto: CameraSettingsDto, current: CameraSettings) = apply(current, accessor(dto))
    }

    /**
     * A plain int copy (outputRotation): rebuild copies raw; the store
     * encode's OutputRotationPolicy coercion (non-cardinal → 0) is the
     * persistence-side rule, applied on save exactly as the store's decode
     * applies its twin.
     */
    internal data class PlainInt(
        override val wireKey: String,
        override val domainField: String,
        val decodeValue: (CameraSettings) -> Int,
        val accessor: (CameraSettingsDto) -> Int,
        val apply: (CameraSettings, Int) -> CameraSettings,
    ) : Convention {
        override fun decode(settings: CameraSettings) = mapOf(wireKey to decodeValue(settings))
        override fun rebuild(dto: CameraSettingsDto, current: CameraSettings) = apply(current, accessor(dto))
    }

    /**
     * The scene-mode free text: decode renders the stored override (null =
     * no override), rebuild runs the presented spelling through the one
     * vocabulary parser ([CameraSettingsEditor.parseSceneMode] — trim /
     * uppercase, the OFF-family folds to null, FACE_DETECTION aliases to
     * FACE_PRIORITY). The parser is wire vocabulary, shared with the
     * in-app writer, so it stays with the mapping rather than the store.
     */
    internal data class SceneModeText(
        override val wireKey: String,
        override val domainField: String,
        val decodeValue: (CameraSettings) -> String?,
        val accessor: (CameraSettingsDto) -> String?,
        val apply: (CameraSettings, String?) -> CameraSettings,
    ) : Convention {
        override fun decode(settings: CameraSettings) = mapOf(wireKey to decodeValue(settings))
        override fun rebuild(dto: CameraSettingsDto, current: CameraSettings) =
            apply(current, accessor(dto)?.let(CameraSettingsEditor::parseSceneMode))
    }

    /**
     * Every camera field, in DTO declaration order. Additive: a new field
     * is one entry carrying its convention; the completeness gate derives
     * both key sets and fails until the entry (or a declared exclusion)
     * exists.
     */
    internal val entries: List<Convention> = listOf(
        ExposureCompensation(
            "exposureCompensation", "exposureCompensation",
            { it.exposureCompensation }, { it.exposureCompensation },
            { settings, value -> settings.copy(exposureCompensation = value) },
        ),
        NullablePositive<Int>(
            "iso", "iso",
            { it.iso }, { it.iso },
            { settings, value -> settings.copy(iso = value) },
        ),
        NullablePositive<Long>(
            "exposureTime", "exposureTime",
            { it.exposureTime }, { it.exposureTime },
            { settings, value -> settings.copy(exposureTime = value) },
        ),
        EnumFallback<FocusMode>(
            "focusMode", "focusMode",
            { it.focusMode }, { it.focusMode },
            { settings, value -> settings.copy(focusMode = value) },
        { name, fallback -> parseEnum(name, fallback) },
        ),
        ClampedNullableFloat(
            "focusDistance", "focusDistance",
            { it.focusDistance }, { it.focusDistance },
            { settings, value -> settings.copy(focusDistance = value) },
        ),
        EnumFallback<WhiteBalance>(
            "whiteBalance", "whiteBalance",
            { it.whiteBalance }, { it.whiteBalance },
            { settings, value -> settings.copy(whiteBalance = value) },
        { name, fallback -> parseEnum(name, fallback) },
        ),
        ClampedNullableInt(
            "colorTemperature", "colorTemperature",
            { it.colorTemperature }, { it.colorTemperature },
            { settings, value -> settings.copy(colorTemperature = value) },
        ),
        ClampedFloat(
            "zoomRatio", "zoomRatio",
            { it.zoomRatio.toDouble() }, { it.zoomRatio.toFloat() },
            { settings, value -> settings.copy(zoomRatio = value) },
        ),
        ClampedInt(
            "frameRate", "frameRate",
            { it.frameRate }, { it.frameRate },
            { settings, value -> settings.copy(frameRate = value) },
        ),
        EnumFallback<Resolution>(
            "resolution", "resolution",
            { it.resolution }, { it.resolution },
            { settings, value -> settings.copy(resolution = value) },
        { name, fallback -> parseEnum(name, fallback) },
        ),
        PlainBool(
            "stabilization", "stabilization",
            { it.stabilization }, { it.stabilization },
            { settings, value -> settings.copy(stabilization = value) },
        ),
        EnumFallback<HdrMode>(
            "hdrMode", "hdrMode",
            { it.hdrMode }, { it.hdrMode },
            { settings, value -> settings.copy(hdrMode = value) },
        { name, fallback -> parseEnum(name, fallback) },
        ),
        SceneModeText(
            "sceneMode", "sceneMode",
            { it.sceneMode }, { it.sceneMode },
            { settings, value -> settings.copy(sceneMode = value) },
        ),
        EnumFallback<NightVisionMode>(
            "nightVisionMode", "nightVisionMode",
            { it.nightVisionMode }, { it.nightVisionMode },
            { settings, value -> settings.copy(nightVisionMode = value) },
        { name, fallback -> parseEnum(name, fallback) },
        ),
        PlainInt(
            "outputRotation", "outputRotation",
            { it.outputRotation }, { it.outputRotation },
            { settings, value -> settings.copy(outputRotation = value) },
        ),
        PlainBool(
            "orientationLocked", "orientationLocked",
            { it.orientationLocked }, { it.orientationLocked },
            { settings, value -> settings.copy(orientationLocked = value) },
        ),
    )

    /**
     * The camera section decoded from the stored document: fold every
     * entry's JSON-ready wire values into one tree and run it through the
     * production DTO adapter — the same
     * [com.squareup.moshi.JsonAdapter.fromJsonValue] `mergeSection` uses,
     * so defaults/nulls/number handling are proven against the wire shape.
     */
    fun decode(settings: CameraSettings): CameraSettingsDto {
        val tree = HashMap<String, Any?>()
        for (entry in entries) tree.putAll(entry.decode(settings))
        return requireNotNull(dtoAdapter.fromJsonValue(tree)) { "The camera decode tree produced no document" }
    }

    /**
     * The PUT rebuild: fold every entry over the STORED document ([current]
     * is the disk truth the handler read), so each entry's untouched field
     * keeps its stored value and the excluded torch pair carries over
     * verbatim — the accumulator starts at [current] and no entry touches
     * it. Numeric clamping beyond the exposure exception is the store
     * encode's, applied when the handler saves the result.
     */
    fun rebuild(dto: CameraSettingsDto, current: CameraSettings): CameraSettings {
        var rebuilt = current
        for (entry in entries) rebuilt = entry.rebuild(dto, rebuilt)
        return rebuilt
    }
}
