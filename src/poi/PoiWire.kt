package com.engineerclient.poi

import java.nio.ByteBuffer

// [13][seq 0-255, wrapping][spot id, 0 none][tenths of a second on it]. TURN is UDP, so the sequence lets a teammate
// drop frames older than the newest. The relay closes the socket on an unknown kind, so 13 goes there only once its sign-in lists it.
object PoiWire {
    const val KIND = 13
    const val MAX_HELD_MS = 25_500L

    class Heard(val seq: Int, val poi: Int, val heldMs: Long)

    fun encode(seq: Int, poi: Int, heldMs: Long): ByteArray =
        byteArrayOf(KIND.toByte(), (seq and 255).toByte(), poi.coerceIn(0, 255).toByte(), (heldMs / 100).coerceIn(0, 255).toByte())

    // A spot this game doesn't know (a newer one's) reads as none.
    fun decode(b: ByteBuffer): Heard? {
        if (b.remaining() != 3) return null
        val seq = b.get().toInt() and 255
        val id = b.get().toInt() and 255
        val tenths = b.get().toInt() and 255
        val poi = if (id != 0 && PointsOfInterest.byId(id) != null) id else 0
        return Heard(seq, poi, tenths * 100L)
    }

    // Fresh sequences are never more than half the range apart.
    fun after(a: Int, b: Int): Boolean = ((a - b) and 255) in 1..127
}
