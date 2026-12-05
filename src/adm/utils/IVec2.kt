package com.adm.utils


// Immutable (x, z) packed in a Long: z high 32 bits, x low.
@JvmInline
value class IVec2 private constructor(val data: Long) {

    constructor(x: Int, z: Int) : this(
        (z.toLong() shl 32) or (x.toLong() and 0xFFFF_FFFFL)
    )

    inline val x: Int
        get() = data.toInt()

    inline val z: Int
        get() = (data shr 32).toInt()

    operator fun component1(): Int {
        return x
    }

    operator fun component2(): Int {
        return z
    }

    operator fun plus(rhs: Int): IVec2 {
        return IVec2(x + rhs, z + rhs)
    }

    operator fun plus(rhs: IVec2): IVec2 {
        return IVec2(x + rhs.x, z + rhs.z)
    }

    operator fun minus(rhs: Int): IVec2 {
        return IVec2(x - rhs, z - rhs)
    }

    operator fun minus(rhs: IVec2): IVec2 {
        return IVec2(x - rhs.x, z - rhs.z)
    }

    operator fun times(rhs: Int): IVec2 {
        return IVec2(x * rhs, z * rhs)
    }

    operator fun div(rhs: Int): IVec2 {
        return IVec2(x / rhs, z / rhs)
    }

    override fun toString(): String {
        return "IVec2(x=$x, z=$z)"
    }
}

val IVec2.sortKey: Int get() = x * 1000 + z