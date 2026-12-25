package com.engineerclient.poi

import java.nio.ByteBuffer

// POI teammate frame over Pose POV party link (PoseShare.shareExtra): [13][seq 0-255 wrap][spot id, 0 none][tenths s on it 0-255].
// sent on change + 4/s through S1-S3. TURN = UDP (loss/reorder): drop older than newest seq -> stale "on EE3" can't follow "off".
// kind 13 free on both paths: TurnLink header fits kinds <=15, used 0-4, 7-12. relay closes socket on unknown kind -> send there
// only once relay sign-in lists 13
object PoiWire {
    const val KIND = 13
    // 255 tenths
    const val MAX_HELD_MS = 25_500L

    class Heard(val seq: Int, val poi: Int, val heldMs: Long)

    fun encode(seq: Int, poi: Int, heldMs: Long): ByteArray =
        byteArrayOf(KIND.toByte(), (seq and 255).toByte(), poi.coerceIn(0, 255).toByte(), (heldMs / 100).coerceIn(0, 255).toByte())

    // null if size invalid; unknown spot (newer build) -> none
    fun decode(b: ByteBuffer): Heard? {
        if (b.remaining() != 3) return null
        val seq = b.get().toInt() and 255
        val id = b.get().toInt() and 255
        val tenths = b.get().toInt() and 255
        val poi = if (id != 0 && PointsOfInterest.byId(id) != null) id else 0
        return Heard(seq, poi, tenths * 100L)
    }

    // a after b w/ wrap; fresh seqs never > half range apart
    fun after(a: Int, b: Int): Boolean = ((a - b) and 255) in 1..127
}
