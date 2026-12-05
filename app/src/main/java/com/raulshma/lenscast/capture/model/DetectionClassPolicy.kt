package com.raulshma.lenscast.capture.model

/**
 * The pure COCO allow-list behind the ML object-detection gate: the motion
 * path fires on any pixel change, but only these classes count as an alert
 * worth sending — people, common pets/livestock, and road vehicles.
 * JVM-tested; no Android types.
 *
 * [filter] preserves this list's order (person first) so the wire payload's
 * `labels` array is deterministic regardless of the detector's own result
 * ordering.
 */
object DetectionClassPolicy {

    /** The three class groups behind the per-group toggles — the one source [ALLOWED_CLASSES] is built from. */
    private val PERSON_CLASSES = listOf("person")
    private val PET_CLASSES = listOf("cat", "dog", "bird", "horse", "sheep", "cow")
    private val VEHICLE_CLASSES = listOf("bicycle", "car", "motorcycle", "bus", "truck")

    /**
     * COCO class names (lowercase, model-metadata spelling) the gate accepts,
     * assembled from the person/pet/vehicle groups. Person; cat, dog, bird,
     * horse, sheep, cow; bicycle, car, motorcycle, bus, truck.
     */
    val ALLOWED_CLASSES: List<String> = PERSON_CLASSES + PET_CLASSES + VEHICLE_CLASSES

    /**
     * The allow-list restricted to the enabled class groups (the persisted
     * per-group toggles). Order stays [ALLOWED_CLASSES] order — person first
     * — whatever the combination, so the wire `labels` array stays
     * deterministic; at least one group must stay enabled (the settings
     * screen never offers an all-off state, and an empty allow-list would
     * suppress every gated event). A label added to a group is covered by
     * that group's toggle — no label lives outside the groups.
     */
    fun allowList(
        includePerson: Boolean,
        includePets: Boolean,
        includeVehicles: Boolean,
    ): List<String> = ALLOWED_CLASSES.filter { label ->
        when {
            label in PERSON_CLASSES -> includePerson
            label in PET_CLASSES -> includePets
            else -> includeVehicles
        }
    }

    /**
     * One detector output: the COCO class label, its 0..1 confidence, and
     * where it sits in the upright picture — null when the detector reports
     * no box. The gate is category-only and never reads the box; the live
     * overlay draws it.
     */
    data class Detection(val label: String, val score: Float, val box: Box? = null)

    /**
     * Where a detection sits in the upright picture: each edge a 0..1
     * fraction of the picture's width or height, measured from its top-left
     * — the picture the stream shows, the one detection zones are drawn on.
     */
    data class Box(val left: Float, val top: Float, val right: Float, val bottom: Float) {
        companion object {
            /** A detector's pixel box over a [width]×[height] picture, as picture fractions. */
            fun normalized(left: Float, top: Float, right: Float, bottom: Float, width: Int, height: Int): Box = Box(
                left = (left / width).coerceIn(0f, 1f),
                top = (top / height).coerceIn(0f, 1f),
                right = (right / width).coerceIn(0f, 1f),
                bottom = (bottom / height).coerceIn(0f, 1f),
            )
        }
    }

    /**
     * The gate verdict: lowercase labels of [allowedClasses] scoring at or
     * above [minScorePercent], deduped (one detection per class is enough to
     * attribute the event), in [ALLOWED_CLASSES] order — person first. An
     * empty result means "nothing of interest" and the caller (the
     * detection coordinator) suppresses the motion event. The full
     * [ALLOWED_CLASSES] list applies when [allowedClasses] is omitted.
     */
    fun filter(
        detections: List<Detection>,
        minScorePercent: Int,
        allowedClasses: List<String> = ALLOWED_CLASSES,
    ): List<String> = accepted(detections, minScorePercent, allowedClasses).map { it.label }

    /**
     * The detections the gate accepts: for each allowed class its best
     * scoring detection at or above [minScorePercent], in [ALLOWED_CLASSES]
     * order — person first, whatever the detector's own result order. Empty
     * means "nothing of interest". [filter] takes the labels from here, and
     * the live overlay draws the boxes.
     */
    fun accepted(
        detections: List<Detection>,
        minScorePercent: Int,
        allowedClasses: List<String> = ALLOWED_CLASSES,
    ): List<Detection> {
        val minScore = minScorePercent / 100f
        return allowedClasses.mapNotNull { allowed ->
            detections
                .filter { it.label.lowercase() == allowed && it.score >= minScore }
                .maxByOrNull { it.score }
        }
    }

    /** UI spelling of a COCO label: `person` → `Person`, `fire hydrant` → `Fire Hydrant`. */
    fun humanReadable(label: String): String =
        label.split(' ').filter { it.isNotEmpty() }.joinToString(" ") { word ->
            word.replaceFirstChar { it.uppercase() }
        }
}
