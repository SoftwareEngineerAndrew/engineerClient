package com.engineerclient.early

/** The newest positions you sent, with when: where the server has you. */
class SentPositions(private val size: Int = 40) {
    private val ns = LongArray(size)
    private val xs = DoubleArray(size)
    private val ys = DoubleArray(size)
    private val zs = DoubleArray(size)
    private var count = 0

    fun add(at: Long, x: Double, y: Double, z: Double) {
        val i = count++ % size
        ns[i] = at; xs[i] = x; ys[i] = y; zs[i] = z
    }

    fun clear() { count = 0 }

    /** When the oldest kept position with your feet within [r] of the block corner [bx], [by], [bz] was sent; null: none was. */
    fun firstWithin(bx: Int, by: Int, bz: Int, r: Int): Long? {
        for (k in minOf(count, size) downTo 1) {
            val i = (count - k) % size
            val dx = xs[i] - bx; val dy = ys[i] - by; val dz = zs[i] - bz
            if (dx * dx + dy * dy + dz * dz < r * r) return ns[i]
        }
        return null
    }

    /** The newest position sent by [at], into [out]; false: none was. */
    fun at(at: Long, out: DoubleArray): Boolean {
        for (k in 1..minOf(count, size)) {
            val i = (count - k) % size
            if (ns[i] > at) continue
            out[0] = xs[i]; out[1] = ys[i]; out[2] = zs[i]
            return true
        }
        return false
    }
}
