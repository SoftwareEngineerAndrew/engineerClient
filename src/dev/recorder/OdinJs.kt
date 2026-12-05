package com.devgineerclient.recorder

// JSON members builder for Odin state lines: `"a":1,"b":"x"` no braces -> drops into Rec.emit. str/num via PacketJson (same char/double-bit fidelity as packet lines).
// safe member that throws (Odin lists mutated on network thread, half-built objects) rewound -> {"@error":...}; rest of line kept.
internal class OdinJs(cap: Int = 256) {
    val sb = StringBuilder(cap)
    private var first = true

    private fun key(name: String): OdinJs {
        if (!first) sb.append(',')
        first = false
        PacketJson.str(sb, name)
        sb.append(':')
        return this
    }

    fun s(name: String, v: String?): OdinJs { key(name); str(sb, v); return this }
    fun n(name: String, v: Number?): OdinJs { key(name); num(sb, v); return this }
    fun b(name: String, v: Boolean?): OdinJs { key(name); sb.append(v?.toString() ?: "null"); return this }

    fun obj(name: String, fill: OdinJs.() -> Unit): OdinJs {
        key(name)
        sb.append('{')
        first = true
        fill()
        sb.append('}')
        first = false
        return this
    }

    fun safe(name: String, write: (StringBuilder) -> Unit): OdinJs {
        key(name)
        val mark = sb.length
        try { write(sb) } catch (t: Throwable) { sb.setLength(mark); PacketJson.error(sb, t) }
        return this
    }

    // each must write exactly one JSON value
    fun <T> arr(name: String, items: Iterable<T>?, each: (StringBuilder, T) -> Unit): OdinJs =
        safe(name) { out -> if (items == null) out.append("null") else array(out, items, each) }

    override fun toString(): String = sb.toString()

    companion object {
        fun str(sb: StringBuilder, v: String?) { if (v == null) sb.append("null") else PacketJson.str(sb, v) }
        fun num(sb: StringBuilder, v: Number?) { if (v == null) sb.append("null") else PacketJson.num(sb, v) }

        fun <T> array(sb: StringBuilder, items: Iterable<T>, each: (StringBuilder, T) -> Unit) {
            sb.append('[')
            var f = true
            for (x in items) { if (!f) sb.append(','); f = false; each(sb, x) }
            sb.append(']')
        }

        fun nums(sb: StringBuilder, vararg v: Number?) {
            sb.append('[')
            v.forEachIndexed { i, x -> if (i > 0) sb.append(','); num(sb, x) }
            sb.append(']')
        }
    }
}
