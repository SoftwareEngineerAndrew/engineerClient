package com.engineerclient.poi

import java.nio.ByteBuffer

object PoiWire {
    const val KIND = 13
    const val MAX_HELD_MS = 25_500L
    class Heard(val seq: Int, val poi: Int, val heldMs: Long)

    fun encode(seq: Int, poi: Int, heldMs: Long): ByteArray =
        byteArrayOf(KIND.toByte(), (seq and 255).toByte(), poi.coerceIn(0, 255).toByte(), (heldMs / 100).coerceIn(0, 255).toByte())

    fun decode(b: ByteBuffer): Heard? {
        if (b.remaining() != 3) return null
        val seq = b.get().toInt() and 255; val id = b.get().toInt() and 255; val tenths = b.get().toInt() and 255
        return Heard(seq, if (id != 0 && PointsOfInterest.byId(id) != null) id else 0, tenths * 100L)
    }

    fun after(a: Int, b: Int): Boolean = ((a - b) and 255) in 1..127
}
