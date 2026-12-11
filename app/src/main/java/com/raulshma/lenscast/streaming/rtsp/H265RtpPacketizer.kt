package com.raulshma.lenscast.streaming.rtsp

/**
 * RTP packetizer for H.265 NAL units (RFC 7798 single NAL + Fragmentation
 * Units), the HEVC sibling of [RtpPacketizer]. The shared skeleton — RTP
 * header writer ([RtpStreamState]), single-NAL dispatch, fragmentation
 * loop — is [AbstractVideoRtpPacketizer]'s, with the same AU discipline:
 * every NAL of an access unit shares the [packetizeAccessUnit] timestamp
 * and the marker bit lands on exactly the last packet of the AU. This class
 * supplies only the H.265 codec knowledge: the 2-byte NAL header and the
 * 3-byte FU header (PayloadHdr + FU header).
 *
 * Wire layouts this class emits, byte-exact:
 *
 * Single NAL unit mode (NAL ≤ `MAX_PACKET_SIZE` total): the RTP payload is
 * the raw NAL unit verbatim — its 2-byte header included, no extra payload
 * header (RFC 7798 §4.4.1).
 *
 * ```
 * +-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+
 * | RTP header (12 bytes, PT=96, marker per AU) | NAL unit ...    |
 * +-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+
 * ```
 *
 * Fragmentation Units (NAL > `MAX_PACKET_SIZE` total), RFC 7798 §4.4.3, the
 * common one-byte FU header form (no DonL):
 *
 * ```
 * 0                   1                   2
 * 0 1 2 3 4 5 6 7 8 9 0 1 2 3 4 5 6 7 8 9 0 1 2 3
 * +-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+
 * |  RTP header (12 bytes)        |                               |
 * +-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+
 * | PayloadHdr (Type=49)          | FU header     | FU payload  ...
 * +-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+
 * ```
 *
 * - PayloadHdr byte 0: `F(1) | 49(6) | layerIdHigh(1)` — i.e.
 *   `(originalByte0 and 0x80) or (49 shl 1) or (originalByte0 and 0x01)`.
 * - PayloadHdr byte 1: the original NAL's byte 1 verbatim (layer-id-low |
 *   temporal-id-plus1).
 * - FU header (1 byte): `S(1) | E(1) | FuType(6)` — 0x80 on the first
 *   fragment, 0x40 on the last, neither in between; the low 6 bits carry the
 *   original NAL type. A receiver reconstructs the original first header
 *   byte as `(PayloadHdr0 and 0x81) or ((fuHeader and 0x3F) shl 1)`.
 *
 * Deliberately NOT handled: aggregation packets (types 48/50), the 2-byte FU
 * header variant with DonL, and PACI — MediaCodec HEVC output is a plain NAL
 * stream and none of our receivers need them.
 */
class H265RtpPacketizer : AbstractVideoRtpPacketizer() {

    override val nalHeaderSize: Int = 2

    override fun fragmentHeader(nalUnit: ByteArray, first: Boolean, last: Boolean): ByteArray {
        // Original 2-byte NAL header: F|type|layerIdHigh | layerIdLow|TID.
        val originalHeader0 = nalUnit[0].toInt() and 0xFF
        val originalHeader1 = nalUnit[1].toInt() and 0xFF
        val originalType = (originalHeader0 shr 1) and 0x3F

        // PayloadHdr: Type=49, F and layerIdHigh preserved from the original header.
        val payloadHdr0 = ((originalHeader0 and 0x80) or (FU_TYPE shl 1) or (originalHeader0 and 0x01)).toByte()
        val payloadHdr1 = originalHeader1.toByte()

        var fuHeader = originalType
        if (first) fuHeader = fuHeader or 0x80
        if (last) fuHeader = fuHeader or 0x40

        return byteArrayOf(payloadHdr0, payloadHdr1, fuHeader.toByte())
    }

    private companion object {
        /** RFC 7798 FU payload type — lives in the 6-bit Type field, so on the wire << 1. */
        const val FU_TYPE = 49
    }
}
