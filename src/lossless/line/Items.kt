package adm.line

// An item as a template and two blanks: its dye and its head's profile (skin), the parts Hypixel animates. Two items
// that differ only in those are the same item; the change between them is cosmetic.
//
// Templates and profiles seen in at least two runs are in the catalogue (items.txt, heads.txt: mined by
// run/run.sh --items and tools/items.mjs), so the log names them by number; any other is written out once a log.
object Items {
    class Tpl(val key: String, val dye: Int, val profile: String?)

    private const val DYE = "\"minecraft:dyed_color\":"
    private const val PROFILE = "\"minecraft:profile\":"
    const val NO_DYE = -1

    val templates: List<String> = Catalogue.text("items.txt").filter { !it.startsWith("#") }
    val heads: List<String> = Catalogue.text("heads.txt").filter { !it.startsWith("#") }
    val templateAt = templates.withIndex().associate { it.value to it.index }
    val headAt = heads.withIndex().associate { it.value to it.index }

    // Per-log dynamic tables for uncatalogued item templates / head profiles (written once per run via item.def/head.def).
    val runTemplates = ArrayList<String>()
    val runTemplateAt = HashMap<String, Int>()
    val runHeads = ArrayList<String>()
    val runHeadAt = HashMap<String, Int>()

    fun warmUp() {
        templates.size
        heads.size
    }

    fun resetRun() {
        runTemplates.clear(); runTemplateAt.clear()
        runHeads.clear(); runHeadAt.clear()
    }

    fun defineTemplate(key: String) {
        if (key !in templateAt && key !in runTemplateAt) {
            runTemplateAt[key] = templates.size + runTemplates.size
            runTemplates += key
        }
    }

    fun defineHead(profile: String) {
        if (profile !in headAt && profile !in runHeadAt) {
            runHeadAt[profile] = heads.size + runHeads.size
            runHeads += profile
        }
    }

    fun templateIndex(key: String): Int? = templateAt[key] ?: runTemplateAt[key]
    fun headIndex(profile: String?): Int? = if (profile == null) null else (headAt[profile] ?: runHeadAt[profile])

    fun templateByIndex(idx: Int): String = if (idx < templates.size) templates[idx] else runTemplates[idx - templates.size]
    fun headByIndex(idx: Int): String = if (idx < heads.size) heads[idx] else runHeads[idx - heads.size]

    // Emits item.def / head.def once per run before any gear line referencing an uncatalogued item or head.
    fun ensure(i: Item?, emit: (Line) -> Unit) {
        if (i == null) return
        val t = of(i)
        if (templateIndex(t.key) == null) {
            defineTemplate(t.key)
            emit(ItemDef(t.key))
        }
        val p = t.profile
        if (p != null && hasProfile(t.key) && headIndex(p) == null) {
            defineHead(p)
            emit(HeadDef(p))
        }
    }

    // the template: the id, then the components with the dye's number as # and the profile's object as #
    fun of(i: Item): Tpl {
        var c = i.components
        var dye = NO_DYE
        var profile: String? = null
        val d = c.indexOf(DYE)
        if (d >= 0) {
            var e = d + DYE.length
            while (e < c.length && c[e].isDigit()) e++
            val n = c.substring(d + DYE.length, e)
            if (n.isNotEmpty() && n.length <= 8 && n.toInt() < 1 shl 24) {
                dye = n.toInt()
                c = c.substring(0, d + DYE.length) + "#" + c.substring(e)
            }
        }
        val p = c.indexOf(PROFILE)
        if (p >= 0 && p + PROFILE.length < c.length && c[p + PROFILE.length] == '{') {
            val s = p + PROFILE.length
            val e = close(c, s)
            profile = c.substring(s, e)
            c = c.substring(0, s) + "#" + c.substring(e)
        }
        return Tpl(i.id + " " + c, dye, profile)
    }

    fun item(t: Tpl, count: Int): Item {
        val sp = t.key.indexOf(' ')
        var c = t.key.substring(sp + 1)
        if (t.profile != null) c = c.replaceFirst("$PROFILE#", PROFILE + t.profile)
        if (t.dye != NO_DYE) c = c.replaceFirst("$DYE#", DYE + t.dye)
        return Item(t.key.substring(0, sp), count, c)
    }

    fun hasDye(key: String) = key.contains("$DYE#")
    fun hasProfile(key: String) = key.contains("$PROFILE#")

    // the index just past the JSON object starting at s
    private fun close(c: String, s: Int): Int {
        var depth = 0
        var k = s
        var quoted = false
        while (k < c.length) {
            val ch = c[k]
            if (quoted) {
                if (ch == '\\') k++ else if (ch == '"') quoted = false
            } else when (ch) {
                '"' -> quoted = true
                '{', '[' -> depth++
                '}', ']' -> if (--depth == 0) return k + 1
            }
            k++
        }
        return c.length
    }
}
