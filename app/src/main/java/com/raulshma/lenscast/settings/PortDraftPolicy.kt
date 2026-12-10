package com.raulshma.lenscast.settings

/**
 * The pure draft policy behind [PortTextField] — the typed-entry ladder the
 * streaming (web) and RTSP port fields shared verbatim: an accept-filter
 * that lets a draft survive out-of-range prefixes while typing ("8" →
 * "80" → "808" → "8080"), a parse+range verdict for the live-apply and the
 * error text, and the external-sync verdict that folds a store change back
 * into the draft. The bounds themselves stay the caller's
 * (`StreamDefaults.WEB_PORT_*` / `RTSP_PORT_*`); this object owns only the
 * draft mechanics, so the two fields can never diverge again.
 */
object PortDraftPolicy {

    /** The longest draft the field ever holds — five digits cover 65535. */
    const val MAX_DIGITS = 5

    /** The parse+range verdict for one draft text. */
    sealed interface Verdict {
        /** In range: the port the field live-applies on every accepted keystroke. */
        data class Valid(val port: Int) : Verdict

        /** Nothing typed yet: applies nothing and shows no error (mid-edit). */
        data object Empty : Verdict

        /** Parses, but below the range's first port. */
        data object BelowMin : Verdict

        /** Parses, but above the range's last port. */
        data object AboveMax : Verdict

        /** Non-empty but unparseable (unreachable through [isAcceptedInput]). */
        data object NotANumber : Verdict

        /** The port to live-apply, or null unless [Valid]. */
        val applicablePort: Int?
            get() = (this as? Valid)?.port

        /**
         * Whether the field paints its error state: any non-empty draft
         * that is not in range — including a typed prefix like "8", which
         * errors while the user is still typing toward a valid port. The
         * empty draft never errors.
         */
        val showsError: Boolean
            get() = this !is Valid && this !is Empty
    }

    /**
     * The keystroke accept-filter: at most [MAX_DIGITS] characters, all
     * digits (`Char.isDigit`, exactly as the two inline copies tested). The
     * empty string passes — clearing the field is a legal mid-edit state.
     * A rejected keystroke leaves the draft untouched.
     */
    fun isAcceptedInput(text: String): Boolean =
        text.length <= MAX_DIGITS && text.all(Char::isDigit)

    /** Parse + range-check one draft against [range]. */
    fun evaluate(text: String, range: IntRange): Verdict {
        if (text.isEmpty()) return Verdict.Empty
        val parsed = text.toIntOrNull() ?: return Verdict.NotANumber
        return when {
            parsed < range.first -> Verdict.BelowMin
            parsed > range.last -> Verdict.AboveMax
            else -> Verdict.Valid(parsed)
        }
    }

    /**
     * Whether an external [externalPort] change overwrites the draft: only
     * when the draft does not already parse to that port. A draft equal to
     * the external value (leading zeros and all, e.g. "08080" against 8080)
     * is left alone — the range is deliberately not consulted, matching the
     * inline copies' `text.toIntOrNull() != port` exactly, so a differing
     * draft (a typed prefix, an empty field) yields to the external value.
     */
    fun shouldSyncExternal(draft: String, externalPort: Int): Boolean =
        draft.toIntOrNull() != externalPort
}
