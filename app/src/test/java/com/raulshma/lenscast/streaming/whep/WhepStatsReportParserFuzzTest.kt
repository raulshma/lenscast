package com.raulshma.lenscast.streaming.whep

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal
import java.math.BigInteger
import java.util.Locale
import kotlin.random.Random

/**
 * [WhepStatsReportParser] under hostile reports: a deterministic corpus
 * fuzzer over `videoOutbound`. The rows are the viewer's own libwebrtc's,
 * handed over by the JNI glue, so the parser must answer a well-formed
 * reading or null for every shape a build, a browser or a broken collector
 * can produce — never throw.
 *
 * ── The contract ──
 * For ANY collection of rows, `videoOutbound` never throws, and asking
 * twice answers the same. Where every `outbound-rtp` row carries a `kind`,
 * the reading is decided by rule: among the `video` sends whose counters
 * are usable (a finite, non-negative number), the row that sent the most
 * bytes answers, ties by id; its path members come from the first
 * `remote-inbound-rtp` row naming that send in `localId`, else the first
 * carrying its ssrc, else from nowhere; and the round trip is read in
 * milliseconds, from nowhere once that is no longer a finite number.
 * Whatever it answers is well-formed: counters non-negative, a frame size
 * positive, a path member finite and non-negative, and a codec either
 * unknown or a wire name.
 *
 * ── The corpus ──
 * a full well-formed report, every member under a foreign type, every
 * member missing, duplicate ids and foreign row types, and three seeded
 * generators — garbage, a field of video sends, a send under a crowd of
 * receiver reports.
 */
class WhepStatsReportParserFuzzTest {

    private val memberNames = listOf(
        "kind", "codecId", "mimeType", "bytesSent", "framesEncoded", "frameWidth", "frameHeight",
        "ssrc", "localId", "packetsSent", "packetsLost", "roundTripTime", "transportId", "payloadType", "fractionLost",
    )
    private val rowTypes = listOf(
        "outbound-rtp", "remote-inbound-rtp", "codec", "inbound-rtp", "remote-outbound-rtp", "transport",
        "candidate-pair", "peer-connection", "csrc", "", "OUTBOUND-RTP",
    )
    /** Small on purpose: ids collide, as they may when a collector reports two sessions at once. */
    private val idPool = listOf(
        "T01_outbound_111", "T01_outbound_222", "T01_remote_inbound_111", "C_vp8", "T01", "", "P", "T01_outbound_111",
    )
    private val stringPool = listOf(
        "video", "audio", "", " ", "C_vp8", "T01_outbound_111", "video/VP8", "video/H264", "audio/opus",
        "video/", "/", "VIDEO/H264", " video ", "x".repeat(1_000), "\u0000",
    )

    /** A member as it can arrive — the JNI glue's boxings — or junk standing in its place. */
    private fun value(random: Random): Any? = when (random.nextInt(12)) {
        0 -> null
        1 -> listOf(0, 1, -1, 111, 741, Int.MAX_VALUE, Int.MIN_VALUE, random.nextInt())[random.nextInt(8)]
        2 -> listOf(0L, -1L, 1_000_000_000_000L, Long.MAX_VALUE, Long.MIN_VALUE, random.nextLong())[random.nextInt(6)]
        3 -> listOf(0.0, -0.0, 0.045, 0.5, -1.0, Double.MAX_VALUE, 1e300, random.nextDouble())[random.nextInt(8)]
        4 -> listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)[random.nextInt(3)]
        5 -> stringPool[random.nextInt(stringPool.size)]
        6 -> random.nextBoolean()
        7 -> random.nextInt().toShort()
        8 -> random.nextInt().toByte()
        9 -> random.nextFloat()
        10 -> BigInteger.TEN.pow(random.nextInt(400))
        else -> BigDecimal.valueOf(random.nextLong(), random.nextInt(40))
    }

    /** A counter a real report carries — finite and non-negative, in any of the glue's boxings — or, now and then, junk. */
    private fun counter(random: Random): Any? = when (random.nextInt(8)) {
        0, 1 -> random.nextInt(1 shl 20)
        2 -> random.nextLong() and 0xFFFF_FFFFL
        3 -> random.nextDouble() * 1e12
        else -> value(random)
    }

    private fun randomMembers(random: Random): Map<String, Any?> = buildMap {
        for (name in memberNames) if (random.nextInt(10) < 4) put(name, value(random))
    }

    /** Seeded garbage: rows of any type under colliding ids, their members a random subset under random types. */
    private fun garbage(random: Random): List<WhepStatRow> =
        List(random.nextInt(12)) { WhepStatRow(rowTypes[random.nextInt(rowTypes.size)], idPool[random.nextInt(idPool.size)], randomMembers(random)) }

    /** A field of video sends, each carrying its `kind`, beside whatever else the report holds. */
    private fun videoSends(random: Random): List<WhepStatRow> {
        val sends = List(random.nextInt(5)) { index ->
            WhepStatRow(
                type = "outbound-rtp",
                id = "OB$index",
                members = mapOf("kind" to "video", "ssrc" to 111 + index, "codecId" to "C$index", "packetsSent" to counter(random)) +
                    mapOf(
                        "bytesSent" to counter(random),
                        "framesEncoded" to counter(random),
                        "frameWidth" to counter(random),
                        "frameHeight" to counter(random),
                    ),
            )
        }
        val codecs = sends.indices.map { index ->
            WhepStatRow("codec", "C$index", mapOf("mimeType" to stringPool[random.nextInt(stringPool.size)], "payloadType" to 96))
        }
        val rest = List(random.nextInt(4)) { index -> WhepStatRow(rowTypes[random.nextInt(rowTypes.size)], "X$index", randomMembers(random)) }
        return (sends + codecs + rest).shuffled(random)
    }

    /** One video send under a crowd of receiver reports, some naming it, some not. */
    private fun receiverReports(random: Random): List<WhepStatRow> {
        val send = WhepStatRow(
            type = "outbound-rtp",
            id = "T01_outbound_111",
            members = mapOf("kind" to "video", "ssrc" to 111, "packetsSent" to counter(random)) +
                mapOf("bytesSent" to counter(random), "framesEncoded" to counter(random), "roundTripTime" to counter(random)),
        )
        val reports = List(random.nextInt(6)) { index ->
            WhepStatRow(
                type = if (random.nextInt(6) == 0) "remote-outbound-rtp" else "remote-inbound-rtp",
                id = if (random.nextInt(8) == 0) "T01_remote_inbound" else "T01_remote_inbound_$index",
                members = buildMap {
                    put("ssrc", if (random.nextBoolean()) 111 else 222)
                    if (random.nextBoolean()) put("localId", if (random.nextBoolean()) "T01_outbound_111" else "T01_outbound_222")
                    put("roundTripTime", counter(random))
                    put("packetsLost", counter(random))
                },
            )
        }
        return (reports + send).shuffled(random)
    }

    /** A connected send-only session's report, built the way the collector fills it. */
    private fun fullReport(): List<WhepStatRow> = listOf(
        WhepStatRow("codec", "C_vp8", mapOf("payloadType" to 96, "mimeType" to "video/VP8", "clockRate" to 90_000)),
        WhepStatRow(
            "outbound-rtp",
            "T01_outbound_111",
            mapOf(
                "ssrc" to 111, "kind" to "video", "codecId" to "C_vp8", "packetsSent" to 741,
                "bytesSent" to 1_062_500L, "framesEncoded" to 240, "frameWidth" to 600, "frameHeight" to 800,
            ),
        ),
        WhepStatRow(
            "remote-inbound-rtp",
            "T01_remote_inbound_111",
            mapOf("ssrc" to 111, "kind" to "video", "localId" to "T01_outbound_111", "roundTripTime" to 0.045, "packetsLost" to 3),
        ),
        WhepStatRow("transport", "T01", mapOf("dtlsState" to "connected", "bytesSent" to 1_300_000L)),
        // The receive-side shape: counters under the same names, on no send.
        WhepStatRow("inbound-rtp", "T01_inbound_222", mapOf("ssrc" to 222, "kind" to "video", "bytesSent" to 9_000_000L, "framesEncoded" to 9_000)),
    )

    /** A member as the usable number the rule counts: finite and non-negative, whatever its boxing. */
    private fun Map<String, Any?>.number(member: String): Double? =
        (this[member] as? Number)?.toDouble()?.takeIf { it.isFinite() && it >= 0.0 }

    private fun WhepStatRow.countsAsSend(): Boolean = members["kind"] == "video" && members.number("bytesSent") != null && members.number("framesEncoded") != null

    /** The reading the contract describes, read off the raw members rather than the parser. */
    private fun byRule(rows: List<WhepStatRow>): WhepVideoOutbound? {
        val chosen = rows.filter { it.type == "outbound-rtp" && it.countsAsSend() }
            .maxWithOrNull(compareBy<WhepStatRow> { it.members.number("bytesSent")!! }.thenBy { it.id })
            ?: return null
        val reports = rows.filter { it.type == "remote-inbound-rtp" }
        val receiver = reports.firstOrNull { it.members["localId"] as? String == chosen.id }
            ?: (chosen.members["ssrc"] as? Number)?.let { ssrc ->
                reports.firstOrNull { (it.members["ssrc"] as? Number)?.toLong() == ssrc.toLong() }
            }
        return WhepVideoOutbound(
            bytesSent = chosen.members.number("bytesSent")!!.toLong(),
            framesEncoded = chosen.members.number("framesEncoded")!!.toLong(),
            codec = null, // the rule says only its shape; the contract asserts that
            width = chosen.members.number("frameWidth")?.toInt()?.takeIf { it > 0 },
            height = chosen.members.number("frameHeight")?.toInt()?.takeIf { it > 0 },
            roundTripTimeMs = (receiver?.members?.number("roundTripTime") ?: chosen.members.number("roundTripTime"))
                ?.times(1_000.0)
                ?.takeIf { it.isFinite() },
            packetsSent = chosen.members.number("packetsSent")?.toLong(),
            packetsLost = receiver?.members?.number("packetsLost")?.toLong(),
        )
    }

    private fun assertContract(rows: List<WhepStatRow>) {
        val video = try {
            WhepStatsReportParser.videoOutbound(rows)
        } catch (t: Throwable) {
            throw AssertionError("a report must never throw — rows: $rows", t)
        }
        try {
            // A report is a map: asking twice answers the same.
            assertEquals(video, WhepStatsReportParser.videoOutbound(rows))

            if (video != null) {
                assertTrue("bytesSent: $video", video.bytesSent >= 0)
                assertTrue("framesEncoded: $video", video.framesEncoded >= 0)
                assertTrue("width: $video", video.width == null || video.width > 0)
                assertTrue("height: $video", video.height == null || video.height > 0)
                assertTrue("roundTripTimeMs: $video", video.roundTripTimeMs?.let { it.isFinite() && it >= 0.0 } ?: true)
                assertTrue("packetsSent: $video", video.packetsSent?.let { it >= 0 } ?: true)
                assertTrue("packetsLost: $video", video.packetsLost?.let { it >= 0 } ?: true)
                val codec = video.codec
                assertTrue(
                    "codec: '$codec'",
                    codec == null || (codec.isNotBlank() && codec.all { !it.isWhitespace() } && codec == codec.lowercase(Locale.ROOT) && '/' !in codec),
                )
            }

            // Where every send says its kind, the rule decides the reading outright.
            if (rows.filter { it.type == "outbound-rtp" }.all { it.members["kind"] != null }) {
                val expected = byRule(rows)
                assertEquals("answered where the rule finds no send, or the reverse", expected != null, video != null)
                if (expected != null && video != null) {
                    assertEquals(expected.bytesSent, video.bytesSent)
                    assertEquals(expected.framesEncoded, video.framesEncoded)
                    assertEquals(expected.width, video.width)
                    assertEquals(expected.height, video.height)
                    assertEquals(expected.roundTripTimeMs, video.roundTripTimeMs)
                    assertEquals(expected.packetsSent, video.packetsSent)
                    assertEquals(expected.packetsLost, video.packetsLost)
                }
            }
        } catch (e: AssertionError) {
            throw AssertionError("${e.message} — rows: $rows", e)
        }
    }

    /** [report] with row [index] replaced by the same row under [members]. */
    private fun withMembers(report: List<WhepStatRow>, index: Int, members: Map<String, Any?>): List<WhepStatRow> {
        val row = report[index]
        return report.toMutableList().also { it[index] = WhepStatRow(row.type, row.id, members) }
    }

    // ── positive control ──

    @Test(timeout = 10_000)
    fun `a well-formed report answers the video send and what its receiver reported`() {
        val video = WhepStatsReportParser.videoOutbound(fullReport())!!

        assertEquals(1_062_500L, video.bytesSent)
        assertEquals(240L, video.framesEncoded)
        assertEquals("vp8", video.codec)
        assertEquals(600, video.width)
        assertEquals(800, video.height)
        assertEquals(45.0, video.roundTripTimeMs!!, 1e-9)
        assertEquals(741L, video.packetsSent)
        assertEquals(3L, video.packetsLost)
        assertContract(fullReport())
    }

    // ── the deterministic corpus ──

    @Test(timeout = 10_000)
    fun `corpus - every member under a foreign type keeps the reading well-formed`() {
        val foreign = listOf<Any?>(
            null, "", "1062500", "0.045", true, false, 0, -1, 7, Int.MIN_VALUE, Long.MAX_VALUE, Long.MIN_VALUE,
            0.0, -0.0, -1.0, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, 1e300, Float.NaN,
            1.toShort(), 2.toByte(), BigInteger.TEN.pow(400), BigDecimal("1E+400"), listOf(1, 2), mapOf("a" to 1), Any(),
        )
        val report = fullReport()
        for (index in report.indices) {
            for (member in memberNames) {
                for (standing in foreign) {
                    assertContract(withMembers(report, index, report[index].members + (member to standing)))
                }
            }
        }
    }

    @Test(timeout = 10_000)
    fun `corpus - every member missing keeps the reading well-formed`() {
        val report = fullReport()
        for (index in report.indices) {
            for (member in memberNames) {
                assertContract(withMembers(report, index, report[index].members - member))
            }
            assertContract(withMembers(report, index, emptyMap()))
        }
    }

    @Test(timeout = 10_000)
    fun `corpus - a row's type and id under any string keep the reading well-formed`() {
        val report = fullReport()
        val types = (stringPool + rowTypes).distinct()
        for (type in types) {
            for (id in stringPool) {
                assertContract(report.map { WhepStatRow(type, id, it.members) })
            }
        }
    }

    @Test(timeout = 10_000)
    fun `corpus - duplicate ids, twin sends and foreign row types keep the reading well-formed`() {
        val report = fullReport()
        val send = report[1]
        val twins = listOf(
            send,
            WhepStatRow(send.type, send.id, send.members),
            WhepStatRow("codec", send.id, mapOf("mimeType" to "video/H264")),
        )
        assertContract(twins + report)
        assertContract(report + twins)
        assertContract(report.drop(1) + report.take(1)) // every prefix moved to the end
        assertContract(report.reversed())
        assertContract(listOf(send, send))
        assertContract(emptyList())
        assertContract(listOf(WhepStatRow("", "", emptyMap())))
    }

    // ── the documented shapes, at their edges ──

    @Test(timeout = 10_000)
    fun `a receiver report naming its send by neither member is nobody's`() {
        val send = fullReport()[1]
        val nobody = WhepStatRow("remote-inbound-rtp", "T01_remote_inbound_111", mapOf("kind" to "video", "roundTripTime" to 0.045, "packetsLost" to 3))
        val video = WhepStatsReportParser.videoOutbound(fullReport() + nobody)!!
        // The report's own row still answers.
        assertEquals(45.0, video.roundTripTimeMs!!, 1e-9)
        assertEquals(3L, video.packetsLost)

        val alone = WhepStatsReportParser.videoOutbound(listOf(send, nobody))!!
        assertNull(alone.roundTripTimeMs)
        assertNull(alone.packetsLost)
        assertEquals(741L, alone.packetsSent)
        assertContract(listOf(send, nobody))
    }

    @Test(timeout = 10_000)
    fun `of two receiver rows naming the same send the first answers, and the report's order is otherwise nobody's`() {
        val send = fullReport()[1]
        val first = WhepStatRow("remote-inbound-rtp", "R1", mapOf("localId" to send.id, "roundTripTime" to 0.02, "packetsLost" to 1))
        val second = WhepStatRow("remote-inbound-rtp", "R2", mapOf("localId" to send.id, "roundTripTime" to 0.09, "packetsLost" to 8))
        assertEquals(20.0, WhepStatsReportParser.videoOutbound(listOf(send, first, second))!!.roundTripTimeMs!!, 1e-9)
        assertEquals(90.0, WhepStatsReportParser.videoOutbound(listOf(second, send, first))!!.roundTripTimeMs!!, 1e-9)
        assertContract(listOf(send, first, second))
        assertContract(listOf(second, send, first))
    }

    @Test(timeout = 10_000)
    fun `a mime type with no sub-type leaves the codec unknown`() {
        // Not something libwebrtc emits — but a wire name is a name, never an empty one.
        for (mimeType in listOf("video/", "/", " ", "")) {
            val rows = listOf(WhepStatRow("codec", "C", mapOf("mimeType" to mimeType)), fullReport()[1])
            assertNull("'$mimeType'", WhepStatsReportParser.videoOutbound(rows)!!.codec)
            assertContract(rows)
        }
    }

    // ── the seeded corpus ──

    @Test(timeout = 10_000)
    fun `corpus - seeded garbage, video sends and receiver reports satisfy the contract`() {
        val random = Random(0x5A1E9)
        var answered = 0
        repeat(3_000) {
            val rows = when (random.nextInt(3)) {
                0 -> garbage(random)
                1 -> videoSends(random)
                else -> receiverReports(random)
            }
            assertContract(rows)
            val video = WhepStatsReportParser.videoOutbound(rows)
            if (video != null) answered++

            // A report is a map: where no two rows share an id, the row order
            // cannot decide which send answers or what it sent. (What its
            // receiver reported can — "the first row naming the send".)
            if (rows.map { it.id }.distinct().size == rows.size) {
                val shuffled = WhepStatsReportParser.videoOutbound(rows.shuffled(random))
                assertEquals(video != null, shuffled != null)
                if (video != null && shuffled != null) {
                    assertEquals(video.bytesSent, shuffled.bytesSent)
                    assertEquals(video.framesEncoded, shuffled.framesEncoded)
                    assertEquals(video.width, shuffled.width)
                    assertEquals(video.height, shuffled.height)
                }
            }
        }
        assertTrue("the corpus never reached the reading branches: $answered", answered > 300)
    }
}
