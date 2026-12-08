package com.engineerclient

import com.google.gson.*
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

// Pure file I/O; testable w/o game.
object ConfigMigration {
    // Settings/files dir name; promote.sh rewrites to "adm" for public build.
    private const val NAME = "engineerclient"
    private const val OLD = "engineerclient"

    // Public build = ADM (ex-Engineer Client): moves EC settings json + config/<OLD>/ to NAME on first start. No-op when NAME==OLD.
    fun rename(gameDir: Path) {
        if (NAME == OLD) return
        val addons = gameDir.resolve("config").resolve("adm").resolve("addons")
        val oldJson = addons.resolve("$OLD.json"); val newJson = addons.resolve("$NAME.json")
        if (Files.exists(oldJson) && !Files.exists(newJson)) {
            val tmp = newJson.resolveSibling("${newJson.fileName}.tmp")
            Files.copy(oldJson, tmp, StandardCopyOption.REPLACE_EXISTING)
            Files.move(tmp, newJson, StandardCopyOption.ATOMIC_MOVE)
        }
        val oldDir = gameDir.resolve("config").resolve(OLD); val newDir = gameDir.resolve("config").resolve(NAME)
        if (Files.isDirectory(oldDir) && !Files.exists(newDir)) Files.move(oldDir, newDir)
    }

    private val VALUE_RENAMES = mapOf("ODIN" to "DEFAULT", "NOAM" to "CLASSIC", "DEVONIAN" to "CHROMA")
    private val RENAMED_VALUE_KEYS = mapOf("Sorting" to "DEFAULT", "Room Prediction" to "BASIC", "Overlay Style" to "CLASSIC", "Scheme" to null)

    fun enumValue(saved: String) = VALUE_RENAMES[saved] ?: saved

    private fun renameValues(list: JsonArray): Boolean {
        var changed = false
        for (m in list) {
            val s = (m as? JsonObject)?.getAsJsonObject("settings") ?: continue
            for ((key, coreTo) in RENAMED_VALUE_KEYS) {
                val v = s[key]?.asStr() ?: continue
                val to = (if (v == "ODIN") coreTo else null) ?: VALUE_RENAMES[v]?.takeIf { v != "ODIN" } ?: continue
                s.addProperty(key, to); changed = true
            }
        }
        return changed
    }

    // One-time renames/folds in <coreDir>/addons/engineerclient.json before ADM reads it.
    fun run(coreDir: Path): Boolean {
        val file = coreDir.resolve("addons").resolve("engineerclient.json")
        val coreFile = coreDir.resolve("adm-config.json")
        if (!Files.exists(file)) return false

        val modules = JsonParser.parseString(Files.readString(file)).asJsonArray
        var changed = false; var coreLoaded = false; var coreData: JsonArray? = null; var coreChanged = false

        fun core(create: Boolean = false): JsonArray? {
            if (!coreLoaded) { coreLoaded = true; coreData = if (Files.exists(coreFile)) JsonParser.parseString(Files.readString(coreFile)).asJsonArray else null }
            if (coreData == null && create) coreData = JsonArray()
            return coreData
        }
        fun ensure(arr: JsonArray, name: String, on: Boolean = true) =
            arr.mod(name) ?: JsonObject().apply { addProperty("name", name); addProperty("enabled", on); add("settings", JsonObject()) }.also(arr::add)

        for ((target, olds) in MODULE_RENAMES) if (renameMod(modules, target, olds)) changed = true

        modules.mod("Legit Zpew")?.sets()?.let { s ->
            val old = s.remove("Teleport") ?: return@let
            for (k in listOf("AOTE / AOTV", "Hyperion")) if (!s.has(k)) s.add(k, old)
            changed = true
        }
        modules.mod("Terminals")?.sets()?.let { s ->
            (s["Gate Warning"] as? JsonObject)?.let { hud ->
                s.remove("Gate Warning"); hud.addProperty("enabled", true)
                if (!s.has("Gate Warning HUD")) s.add("Gate Warning HUD", hud)
                s.addProperty("Enable Gate Warning", true); changed = true
            }
            (s["Done Warning"] as? JsonObject)?.let { hud ->
                s.remove("Done Warning"); if (!s.has("Done Warning HUD")) s.add("Done Warning HUD", hud); changed = true
            }
        }
        modules.mod("Tick Timers")?.sets()?.let { s ->
            val ticks = s.remove("Goldor In Death Ticks") ?: return@let
            val up = s.remove("Goldor Tick Up")?.asBoolean == true
            if (!s.has("Goldor Count")) s.addProperty("Goldor Count", if (!ticks.asBoolean) "PHASE" else if (up) "UP" else "DOWN")
            changed = true
        }
        run {
            val tg = modules.mod("Dungeon Breaker Torch Guard"); val bd = core()?.mod("Breaker Display")
            if (tg == null && bd == null) return@run
            if (modules.mod("Dungeonbreaker") == null) {
                val tgOn = tg.isOn(); val bdOn = bd.isOn()
                val s = ensure(modules, "Dungeonbreaker", tgOn || bdOn).apply { addProperty("enabled", tgOn || bdOn) }.sets()
                s.addProperty("Torch Guard", tgOn); s.addProperty("Charges Display", bdOn); bd?.sets()?.copyTo(s)
            }
            tg?.let(modules::remove); if (bd != null) { core()!!.remove(bd); coreChanged = true }; changed = true
        }
        modules.mod("ADS")?.sets()?.let { ads ->
            val old = ads.remove("Shortbow Cooldown") ?: return@let; changed = true
            if (!ads.has("Shortbow Shot Cooldown") && old.isJsonPrimitive && old.asDouble != 2.0) ads.add("Shortbow Shot Cooldown", old)
        }
        modules.mod("ADR")?.sets()?.let { adr ->
            val old = adr.remove("Private Runs") ?: return@let; changed = true
            if (!adr.has("Unlisted Runs")) { adr.add("Unlisted Runs", old); adr.addProperty("Unlisted Runs Checked", true) }
        }
        modules.mod("Dupe Class Warning")?.let { dupe ->
            val dupes = dupe.isOn(); val solo = modules.mod("Class Warning").isOn()
            if (dupes || solo) {
                val to = ensure(modules, "Class Warning").apply { addProperty("enabled", true) }.sets()
                for ((k, v) in dupe.sets().entrySet()) if (!solo || !to.has(k)) to.add(k, v)
                to.addProperty("Solo M7 Archer", solo); to.addProperty("Solo F7 Mage", solo); to.addProperty("Duplicate Class", dupes)
            }
            modules.remove(dupe); changed = true
        }

        for ((mod, renames) in SIMPLE_SETTING_RENAMES) modules.mod(mod)?.sets()?.let { if (it.renameKeys(renames)) changed = true }

        for ((oldName, enabledKey, keys) in RS_FOLDS) {
            val old = modules.mod(oldName) ?: continue
            val rs = ensure(modules, "Random Stuff").sets()
            if (!rs.has(enabledKey)) rs.addProperty(enabledKey, old.isOn(true))
            old.sets().let { from -> for (k in keys) from[k]?.let { if (!rs.has(k)) rs.add(k, it) } }
            modules.remove(old); changed = true
        }

        val own = coreDir.parent.resolve(NAME)
        if (Files.isDirectory(own.resolve("betterpf")) && !Files.exists(own.resolve("adr"))) Files.move(own.resolve("betterpf"), own.resolve("adr"))

        modules.mod("Random Stuff")?.let { rs ->
            val from = rs.sets()
            val hm = HEALTH_MANA_KEYS.filter(from::has)
            if (hm.isNotEmpty() && modules.mod("Health & Mana") == null) {
                val to = ensure(modules, "Health & Mana", rs.isOn(true)).sets(); for (k in hm) to.add(k, from.remove(k)); changed = true
            }
            val tm = TIMERS_KEYS.filterKeys(from::has)
            if (tm.isNotEmpty() && modules.mod("Timers") == null) {
                val to = ensure(modules, "Timers", rs.isOn(true)).sets(); for ((o, n) in tm) to.add(n, from.remove(o)); changed = true
            }
        }
        modules.mod("Agro Leaderboard")?.let {
            if (modules.mod("Agro Sphere") != null) return@let
            val s = it.sets(); val sphere = s.remove("Sphere Mode").asBoolOr(true); s.remove("Agro Leaderboard")
            it.addProperty("name", "Agro Sphere"); it.addProperty("enabled", it.isOn(true) && sphere); changed = true
        }
        modules.mod("BR Roles")?.sets()?.let { br ->
            val old = br.remove("Doorer Kills") ?: return@let
            if (!br.has("Door Kills")) br.addProperty("Door Kills", if (old.asBoolOr()) "ALWAYS" else "NEVER"); changed = true
        }
        modules.mod("Aeterna")?.let { mod ->
            if (modules.mod("Render Engine") != null) return@let
            mod.addProperty("name", "Render Engine"); val s = mod.sets(); s.renameKeys(AETERNA_RENAMES)
            s.remove("Virtual Menu Cursor")?.let { v -> if (!s.has("Menu Cursor")) s.addProperty("Menu Cursor", if (v.asBoolOr()) "VIRTUAL" else "NORMAL") }
            changed = true
        }
        modules.mod("Storm Phase")?.let { sp ->
            val from = sp.sets(); val sub = ensure(modules, "Sub Splits").sets()
            if (sub.has("Show Crush Info")) return@let
            val hitbox = from.remove("Crush Hitbox").asBoolOr(true)
            sub.addProperty("Show Crush Info", sp.isOn(true) && hitbox)
            for (k in STORM_HITBOX_KEYS) from.remove(k)?.let { if (!sub.has(k)) sub.add(k, it) }
            changed = true
        }
        modules.mod("Sub Splits")?.sets()?.let { sub ->
            for ((key, value) in sub.entrySet().toList()) if (key.endsWith(" Detail")) when (value.asStr()) {
                "Extreme" -> { sub.addProperty(key, "Debug"); changed = true }
                "Off" -> { sub.addProperty(key, "Compact"); (sub[key.removeSuffix(" Detail") + " Sub Splits"] as? JsonObject)?.addProperty("enabled", false); changed = true }
            }
        }
        modules.mod("POV Previews")?.sets()?.let { pov ->
            val old = pov.remove("Show In") ?: return@let; changed = true
            POV_SHOW_IN[old.asStr()]?.let { if (!pov.has(it)) pov.addProperty(it, true) }
        }
        modules.mod("Term Info")?.let { ti ->
            val on = ti.isOn(true); val from = ti.sets()
            if (modules.mod("Recore") == null) {
                val recore = ensure(modules, "Recore").sets()
                for ((k, v) in from.entrySet()) if (k.startsWith("Core ")) recore.add(recoreKey(k), v)
                if (!on) recore.addProperty("Core Leap Highlight", false)
            }
            val timers = ensure(modules, "Timers").sets()
            if (!timers.has("Section Time")) (from["Section Time"] as? JsonObject)?.deepCopy()?.let {
                it.addProperty("enabled", on && from["Section Times"].asBoolOr(true) && it.isOn(true)); timers.add("Section Time", it)
            }
            from["Section Time Seconds"]?.let { if (!timers.has("Section Time Seconds")) timers.add("Section Time Seconds", it) }
            core()?.let { c ->
                val ts = ensure(c, "Terminals Status", false); val tss = ts.sets()
                val ours = (from["Term Info"] as? JsonObject)?.takeIf { on && it["enabled"]?.asBoolean != false }
                if (!tss.has("Look")) tss.addProperty("Look", if (ours != null) "ADM" else "ODIN")
                if (!tss.has("Simple Mode")) tss.addProperty("Simple Mode", from["Simple Mode"].asBoolOr())
                if (ours != null && !(ts.isOn() && (tss["Term Info"] as? JsonObject)?.isOn() == true)) { ts.addProperty("enabled", true); tss.add("Term Info", ours.deepCopy()) }
                coreChanged = true
            }
            modules.remove(ti); changed = true
        }
        modules.mod("Sub Splits")?.let { ss ->
            val sub = ss.sets(); val keys = sub.keySet().filter { it.startsWith("Core ") || it == "Paste Last In Core" }
            if (keys.isEmpty()) return@let
            val subOn = ss.isOn(true)
            val recore = modules.mod("Recore") ?: ensure(modules, "Recore").also {
                it.addProperty("enabled", subOn && (sub["Core Leap Highlight"].asBoolOr(true) || sub["Paste Last In Core"].asBoolOr()))
                if (!subOn) it.sets().addProperty("Core Leap Highlight", false)
            }
            val to = recore.sets(); for (k in keys) sub.remove(k).let { if (!to.has(recoreKey(k))) to.add(recoreKey(k), it) }; changed = true
        }
        core()?.let { c ->
            c.mod("Player Display")?.sets()?.let { src ->
                if (HEALTH_MANA_BAR_KEYS.any(src::has)) {
                    val dst = ensure(modules, "Health & Mana").sets()
                    if (HEALTH_MANA_BAR_KEYS.none(dst::has)) { for (k in HEALTH_MANA_BAR_KEYS) src[k]?.let { dst.add(k, it) }; changed = true }
                }
            }
            val coreSplits = c.mod("Splits")?.sets()
            if ((modules.mod("Sub Splits")?.sets()?.get("Splits") as? JsonObject)?.isOn() == true && coreSplits != null && !coreSplits.has("Look")) {
                coreSplits.addProperty("Look", "ENGINEER_SPLITS"); coreChanged = true; changed = true
            }
        }
        modules.mod("Terminals Status")?.let { modules.remove(it); changed = true }

        run {
            val sm = modules.mod("Sound Manager"); val mono = modules.mod("Mono Audio")
            if ((sm == null && mono == null) || modules.mod("Sounds") != null) return@run
            val smOn = sm.isOn(); val monoOn = mono.isOn()
            val to = ensure(modules, "Sounds", smOn || monoOn).apply { addProperty("enabled", smOn || monoOn) }.sets()
            to.addProperty("Mono Audio", monoOn); if (smOn) sm?.sets()?.get("Volumes")?.let { to.add("Volumes", it) }
            listOfNotNull(sm, mono).forEach(modules::remove); changed = true
        }
        run {
            val names = modules.mod("Name Changer"); val server = modules.mod("Server ID Hider"); val tags = modules.mod("Nametag Tweaks")
            if (listOf(names, server, tags).all { it == null } || modules.mod("Scoreboard and Nametags") != null) return@run
            val to = ensure(modules, "Scoreboard and Nametags", names.isOn() || server.isOn() || tags.isOn()).sets()
            to.addProperty("Name Changer", names.isOn()); to.addProperty("Server ID Hider", server.isOn())
            for (m in listOf(names, server)) m?.sets()?.copyTo(to, overwrite = true, skip = SKIP_KEYBIND)
            if (tags.isOn()) tags!!.sets().copyTo(to, overwrite = true, skip = SKIP_KEYBIND)
            listOfNotNull(names, server, tags).forEach(modules::remove); changed = true
        }
        modules.mod("Goldor Helper")?.let { gh ->
            if (modules.mod("Positional Messages") != null) return@let
            val on = gh.isOn(); val from = gh.sets()
            core()?.let { c ->
                fun hud(key: String) = from[key]?.deepCopy()?.also { if (!on && it.isJsonObject) it.asJsonObject.addProperty("enabled", false) }
                val melody = ensure(c, "Melody Message", false); hud("Melody Alert")?.let { melody.sets().add("Melody Alert", it) }
                if (on && !melody.isOn()) melody.addProperty("enabled", true)
                val ts = ensure(c, "Terminals Status", false); val ts2 = ts.sets()
                for (k in listOf("Current Section", "Section Progress")) hud(k)?.let { ts2.add(k, it) }
                from["Color Progress"]?.let { ts2.add("Color Progress", it) }
                if (on && !ts.isOn()) { ts.addProperty("enabled", true); ts2.addProperty("Waypoints", false); (ts2["Term Info"] as? JsonObject)?.addProperty("enabled", false) }
                coreChanged = true
            }
            for (k in listOf("Melody Alert", "Current Section", "Section Progress", "Color Progress")) from.remove(k)
            gh.addProperty("name", "Positional Messages"); changed = true
        }
        modules.mod("Freeze Display")?.let { fd ->
            if (modules.mod("Lag Warning") != null) return@let
            fd.addProperty("name", "Lag Warning"); fd.sets().renameKey("Freeze Display", "Lag Warning"); changed = true
        }
        modules.mod("POV Previews")?.let { pov ->
            val c = core() ?: return@let; val to = ensure(c, "Leap Menu", false).sets()
            if (to.has("Show POV Previews")) return@let
            to.addProperty("Show POV Previews", pov.isOn()); pov.sets().copyTo(to, skip = SKIP_KEYBIND); coreChanged = true
        }
        core()?.let { c ->
            if (renameMod(c, "Mob Highlight", listOf("Highlight"))) coreChanged = true
            if (renameMod(c, "Puzzles", listOf("Puzzle Solvers"))) coreChanged = true
            val ding = modules.mod("Creeper Beams Ding"); val overlay = modules.mod("Puzzle Overlay")
            if (ding != null || overlay != null) {
                val to = ensure(c, "Puzzles", true).sets()
                ding?.let { d ->
                    to.addProperty("Creeper Beams Ding", d.isOn())
                    for ((k, v) in d.sets().entrySet()) if (k != "Keybind") to.add(if (k == "Remove Creeper Hurt" || k == "Remove Explosion") k else "Ding $k", v)
                    modules.remove(d)
                }
                overlay?.let { o ->
                    val on = o.isOn()
                    for ((k, v) in o.sets().entrySet()) when (k) {
                        "Keybind" -> {}
                        "Puzzle Overlay" -> to.add(k, v.deepCopy().also { if (!on && it.isJsonObject) it.asJsonObject.addProperty("enabled", false) })
                        "Style", "Player Names" -> to.add("Overlay $k", v); else -> to.add(k, v)
                    }
                    modules.remove(o)
                }
                coreChanged = true; changed = true
            }
        }
        modules.mod("Sound Tweaks")?.let { st ->
            val on = st.isOn(true); val fresh = modules.mod("Sounds") == null
            val to = ensure(modules, "Sounds").also { if (on || fresh) it.addProperty("enabled", on) }.sets()
            for (k in listOf("Mute Cooldown Sound", "Old Tuba Sound", "Old Ragnarock Sound")) to.addProperty(k, on && (st.sets()[k]?.asBoolean ?: true))
            modules.remove(st); changed = true
        }
        modules.mod("Bonzo Sound")?.let { b ->
            val on = b.isOn(); val fresh = modules.mod("Sounds") == null
            val to = ensure(modules, "Sounds").also { if (on || fresh) it.addProperty("enabled", on) }.sets()
            to.addProperty("Bonzo Sound", on)
            for ((k, v) in b.sets().entrySet()) if (k != "Keybind") to.add("Bonzo $k", v)
            modules.remove(b); changed = true
        }
        run {
            if (modules.mod("Arrows") != null) return@run
            val quiver = core()?.mod("Quiver Display"); val fix = modules.mod("Arrow Fix"); val swap = modules.mod("Arrow Swap Title")
            val hit = modules.mod("Arrow Hit Sound"); val rc = modules.mod("Render Cleanup"); val rs = modules.mod("Random Stuff")
            if (listOf(quiver, fix, swap, hit, rc, rs).all { it == null }) return@run
            val to = ensure(modules, "Arrows").sets()
            to.addProperty("No Shortbow Pullback", fix.isOn()); to.addProperty("Quiver Display", quiver.isOn()); quiver?.sets()?.copyTo(to, overwrite = true)
            swap?.let { sw -> to.add("Arrow Swap Title", ((sw.sets()["Arrow Swap Title"] as? JsonObject)?.deepCopy() ?: JsonObject()).apply { addProperty("enabled", sw.isOn(true)) }) }
            to.addProperty("Arrow Hit Sound", hit.isOn())
            hit?.sets()?.let { s -> for (k in listOf("Sound", "Sound Pitch", "Sound Volume")) s[k]?.let { to.add("Hit $k", it) } }
            for ((m, keys) in listOf(rc to listOf("Hide Grounded Arrows", "Hide Stuck Arrows"), rs to listOf("Hide Own Arrows Nearby"))) {
                val from = m?.sets() ?: continue
                for (k in keys) from.remove(k)?.takeIf { it.isJsonPrimitive }?.let { to.addProperty(k, m.isOn() && it.asBoolean) }
            }
            listOfNotNull(fix, swap, hit).forEach(modules::remove); if (quiver != null) { core()!!.remove(quiver); coreChanged = true }; changed = true
        }
        run {
            val folded = VISIBILITY_SWITCHES.keys.mapNotNull { modules.mod(it) }; if (folded.isEmpty()) return@run
            val existing = modules.mod("Visibility"); val anyOn = existing.isOn() || folded.any { it.isOn() }
            val to = (existing ?: ensure(modules, "Visibility")).apply { addProperty("enabled", anyOn) }.sets()
            for (m in folded) {
                val name = m["name"].asString
                m.sets().copyTo(to, skip = if (name == "Screen Tweaks") emptySet() else SKIP_KEYBIND)
                if (anyOn && !m.isOn()) for (k in VISIBILITY_SWITCHES.getValue(name)) to.addProperty(k, false)
            }
            folded.forEach(modules::remove); changed = true
        }
        modules.mod("Random Stuff")?.let { rs ->
            val old = rs.sets().remove("Party Finder Classes") ?: return@let; changed = true
            val c = core() ?: return@let; val on = rs.isOn(true) && old.asBoolOr()
            val bpf = ensure(c, "Better Party Finder", false); val s = bpf.sets()
            if (s.has("Show Missing List")) return@let
            s.addProperty("Show Missing List", on)
            if (on && !bpf.isOn()) { bpf.addProperty("enabled", true); s.addProperty("Stats display", false); s.addProperty("Send Kick Line", false) }
            coreChanged = true
        }
        core()?.mod("Mob Highlight")?.sets()?.let { if (it.remove("Teammate Class Glow") != null) coreChanged = true }
        run {
            val c = core(); val phase = modules.mod("Phase Timers"); val timers = modules.mod("Timers"); val coreTicks = c?.mod("Tick Timers")
            if (listOf(phase, timers, coreTicks).all { it == null } || modules.mod("Tick Timers") != null) return@run
            fun hudOff(s: JsonObject, key: String) = ((s[key] as? JsonObject) ?: JsonObject().also { s.add(key, it) }).addProperty("enabled", false)
            val anyOn = phase.isOn() || timers.isOn() || coreTicks.isOn()
            val to = ensure(modules, "Tick Timers", anyOn).apply { addProperty("enabled", anyOn) }.sets()
            for (m in listOfNotNull(phase, timers)) m.sets().copyTo(to)
            coreTicks?.sets()?.let { s -> for (k in CORE_TICK_TIMERS_KEYS) s[k]?.let { to.add(k, it) } }
            if (anyOn) {
                if (!phase.isOn()) for (k in PHASE_TIMERS_SWITCHES) to.addProperty(k, false)
                if (!timers.isOn()) for (k in TIMERS_HUDS) hudOff(to, k)
                if (!coreTicks.isOn()) hudOff(to, "Fire Freeze Hud")
            }
            listOfNotNull(phase, timers).forEach(modules::remove)
            val relinks = listOf("Phase Timers/" to "Tick Timers/", "Timers/" to "Tick Timers/")
            relinkHuds(modules, relinks); if (c != null) { coreTicks?.let(c::remove); relinkHuds(c, relinks); coreChanged = true }; changed = true
        }
        run {
            if (modules.mod("Terminals") != null || modules.mod("Terminal GUIs") != null || modules.mod("Terminal Section") != null) return@run
            val c = core(); val olds = TERMINAL_SECTIONS.mapNotNull { (n, sw, inC) -> (if (inC) c?.mod(n) else modules.mod(n))?.let { Triple(it, sw, inC) } }
            if (olds.isEmpty()) return@run
            val to = ensure(modules, "Terminals").sets()
            for ((m, switch, _) in olds) {
                if (switch != null) to.addProperty(switch, m.isOn())
                for ((k, v) in m.sets().entrySet()) if (k !in TERMINAL_DROPPED) when (k) {
                    "Render type" -> to.addProperty("Solver Style", if (v.asStr() == "CUSTOM_GUI") "CUSTOM" else "VANILLA")
                    "Stop Melody Solver" -> to.addProperty("Melody Solver", !v.asBoolOr())
                    else -> (TERMINAL_RENAMES[k] ?: k).let { name -> if (!to.has(name)) to.add(name, v) }
                }
            }
            val relinks = TERMINAL_SECTIONS.map { (old, _, _) -> "$old/" to "Terminals/" }
            for ((m, _, inC) in olds) if (!inC) modules.remove(m)
            relinkHuds(modules, relinks); if (c != null) { for ((m, _, inC) in olds) if (inC) c.remove(m); relinkHuds(c, relinks); coreChanged = true }
            changed = true
        }
        run {
            val c = core(); val dw = c?.mod("Dungeon Waypoints"); val tw = c?.mod("Temporary Waypoints"); val bw = modules.mod("Boss Waypoints")
            if (listOf(dw, tw, bw).all { it == null } || c?.mod("Waypoints") != null) return@run
            val cc = core(true)!!
            val w = (dw ?: JsonObject().apply { add("settings", JsonObject()) }.also(cc::add)).apply { addProperty("name", "Waypoints"); addProperty("enabled", dw.isOn() || bw.isOn() || tw.isOn()) }
            tw?.let { w.sets().addProperty("Party Waypoints", it.isOn() && (it.sets()["From Party Chat"]?.asBoolean ?: true)); cc.remove(it) }
            coreChanged = true; bw?.let { modules.remove(it); changed = true }
        }
        modules.mod("SS Practice")?.let { ssp ->
            val to = ensure(modules, "Devices").sets()
            if (!to.has("Enable SS Practice")) to.addProperty("Enable SS Practice", ssp.isOn(true))
            for ((k, v) in ssp.sets().entrySet()) { val key = if (k == "Size") "Practice Size" else k; if (!to.has(key)) to.add(key, v) }
            modules.remove(ssp); changed = true
        }
        run {
            if (modules.mod("Devices")?.sets()?.has("Enable Simon Says") == true) return@run
            val c = core() ?: return@run; val olds = DEVICE_SECTIONS.mapNotNull { (n, sw) -> c.mod(n)?.let { Triple(it, n, sw) } }
            if (olds.isEmpty()) return@run
            val to = ensure(modules, "Devices").sets()
            for ((m, name, switch) in olds) {
                to.addProperty(switch, m.isOn())
                for ((k, v) in m.sets().entrySet()) if (k !in DEVICE_DROPPED) (DEVICE_RENAMES["$name/$k"] ?: k).let { if (!to.has(it)) to.add(it, v) }
                c.remove(m)
            }
            coreChanged = true; changed = true
        }
        run {
            val c = core() ?: return@run; if (c.mod("Secrets") != null) return@run
            val sc = c.mod("Secret Clicked"); val ih = modules.mod("Item Highlight"); val cc = modules.mod("Close Chest On Key"); val wp = c.mod("Waypoints")
            val sw = wp?.sets()?.let { w -> SECRET_WAYPOINT_KEYS.filter(w::has).associateWith { w.remove(it) } }.orEmpty()
            if (sc == null && ih == null && cc == null && sw.isEmpty()) return@run
            val swOn = wp.isOn() && sw["Secret Waypoints"].asBoolOr(); val anyOn = sc.isOn() || ih.isOn() || cc.isOn() || swOn
            val to = (sc ?: JsonObject().apply { add("settings", JsonObject()) }.also(c::add)).apply { addProperty("name", "Secrets"); addProperty("enabled", anyOn) }.sets()
            to.remove("Secret Boxes Dropdown"); to.remove("Secret Chime Dropdown")
            if (anyOn && !sc.isOn()) { to.addProperty("Secret Boxes", false); to.addProperty("Secret Chime", false) }
            for ((k, v) in sw) if (k != "Secret Waypoint Settings" && !to.has(k)) to.add(k, v)
            if (anyOn && !swOn && sw.isNotEmpty()) to.addProperty("Secret Waypoints", false)
            to.addProperty("Item Highlight", ih.isOn())
            ih?.sets()?.let { s -> for (k in ITEM_HIGHLIGHT_KEYS) s[k]?.let { if (!to.has(k)) to.add(k, it) } }
            to.addProperty("Close Chest On Key", cc.isOn())
            coreChanged = true; listOfNotNull(ih, cc).forEach { modules.remove(it); changed = true }
        }
        core()?.let { if (renameMod(it, "Highlights", listOf("Mob Highlight"))) coreChanged = true }
        run {
            if (modules.mod("Clear Info") != null) return@run
            val c = core(); val mi = c?.mod("Map Info"); val es = c?.mod("Extra Stats")
            val st = modules.mod("Score Time"); val ra = modules.mod("Room Alerts"); val cb = modules.mod("Clear Breakdown")
            if (listOf(mi, es, st, ra, cb).all { it == null }) return@run
            val to = ensure(modules, "Clear Info").sets()
            fun cp(m: JsonObject?, keys: Map<String, String>) = m?.sets()?.let { f -> for ((k, dst) in keys) f[k]?.let { if (!to.has(dst)) to.add(dst, it) } }
            fun snd(p: String) = listOf("Sound", "Sound Id", "Sound Pitch", "Sound Volume").associateWith { p + it }
            to.addProperty("Enable Map Info", mi.isOn()); cp(mi, mapOf("Full Hud" to "Map Info HUD", "Disable in boss" to "Disable in boss", "300 Score Alert" to "300 Score Alert", "Highlight Portal" to "Highlight Portal", "Paul Score" to "Paul Score"))
            to.addProperty("Enable Score Time", st.isOn()); cp(st, mapOf("S Score" to "S Score", "Min Secrets" to "Min Secrets", "Alert" to "Score Time Title") + snd("Score Time "))
            to.addProperty("Enable Room Alerts", ra.isOn()); cp(ra, listOf("Cleared", "Secrets Done", "Display Time", "Key Rooms", "No Blood Room").associateWith { it } + snd("Room Alert "))
            to.addProperty("Enable Extra Stats", es.isOn()); cp(es, listOf("Show Bits", "Show Class EXP", "Show Combat Stats", "Show Team Stats", "Show Teammates").associateWith { it })
            to.addProperty("Enable Clear Breakdown", cb.isOn())
            modules.mod("Clear Info")?.addProperty("enabled", listOf(mi, es, st, ra, cb).any { it.isOn() })
            listOfNotNull(st, ra, cb).forEach(modules::remove); if (mi != null || es != null) { listOfNotNull(mi, es).forEach(c!!::remove); coreChanged = true }
            changed = true
        }
        modules.mod("Health & Mana")?.let { hm ->
            val c = core() ?: return@let; val on = hm.isOn(); val pd = ensure(c, "Player Display", on)
            hm.sets().copyDisableOff(pd.sets(), on, SKIP_KEYBIND) { it == "Hide Health/Mana Above %" }
            if (on && !pd.isOn()) pd.addProperty("enabled", true); coreChanged = true; modules.remove(hm); changed = true
        }
        modules.mod("Random Stuff")?.let { rs ->
            val from = rs.sets(); val rsOn = rs.isOn()
            fun move(name: String, switches: List<String>, others: List<String>, ownSwitches: List<String>, defaultOn: Boolean) {
                if ((switches + others).none(from::has)) return
                val existing = modules.mod(name); val wasOn = existing?.get("enabled")?.asBoolean ?: defaultOn
                val target = existing ?: ensure(modules, name, wasOn); val to = target.sets(); var anyOn = false
                for (k in switches) {
                    val v = from.remove(k) ?: continue; val on = rsOn && v.isJsonPrimitive && v.asJsonPrimitive.isBoolean && v.asBoolean
                    anyOn = anyOn || on; if (!to.has(k)) to.add(k, if (rsOn) v else JsonPrimitive(false))
                }
                for (k in others) from.remove(k)?.let { if (!to.has(k)) to.add(k, it) }
                if (anyOn && !wasOn) { target.addProperty("enabled", true); for (k in ownSwitches) to.addProperty(k, false) }
                changed = true
            }
            move("Visibility", RS_VISIBILITY_SWITCHES, RS_VISIBILITY_OTHERS, VISIBILITY_SWITCHES.values.flatten(), false)
            move(if (modules.mod("Terminal GUIs") != null) "Terminal GUIs" else "Terminals", listOf("Hide Numbers' Numbers"), listOf("Show Next Numbers"), TERMINAL_SECTIONS.mapNotNull { it.second }, true)
        }
        modules.mod("LCM Melee Warning")?.let { lcm ->
            val c = core() ?: return@let; val on = lcm.isOn(); val beam = ensure(c, "Mage Beam", false); val to = beam.sets()
            to.addProperty("LCM Melee Warning", on)
            lcm.sets()["Play Sound"]?.let { to.add("Melee Warning Sound", it) }; lcm.sets()["Repeat Every"]?.let { to.add("Melee Warning Repeat", it) }
            if (on && !beam.isOn()) beam.addProperty("enabled", true); coreChanged = true; modules.remove(lcm); changed = true
        }
        modules.mod("Scoreboard and Nametags")?.let { sn ->
            val on = sn.isOn(); val vis = ensure(modules, "Visibility")
            sn.sets().copyDisableOff(vis.sets(), on, SN_SKIP_KEYS) { it != "Hide Address" }
            if (on && !vis.isOn()) vis.addProperty("enabled", true); modules.remove(sn); changed = true
        }
        core()?.mod("Camera")?.let { cam ->
            val v = cam.sets().remove("Hide Portal Overlay") ?: return@let
            ensure(modules, "Visibility").sets().addProperty("Hide Portal Overlay", cam.isOn() && v.asBoolean); coreChanged = true; changed = true
        }
        core()?.mod("Puzzles")?.sets()?.let { if (it.renameKey("Draft prompt", "Draft")) coreChanged = true }
        core()?.mod("Dungeon Map")?.sets()?.let { s ->
            if (s.has("LCM Normal Room")) {
                val lcmOn = s["LCM Style"]?.asBoolean == true
                for ((from, to) in LCM_COLOR_PAIRS) s.remove(from)?.let { if (lcmOn || to == "Rare Room" || to == "Outline Width" || to == "Own Marker Color") s.add(to, it) }
                coreChanged = true
            }
        }
        core()?.mod("Etherwarp")?.let { ew ->
            val old = ew.sets(); val on = old.remove("Legit Zpew") ?: return@let
            val moved = JsonObject().apply { for (key in ZPEW_KEYS) old.remove(key)?.let { add(key, it) } }
            if (modules.mod("Legit Zpew") == null) modules.add(JsonObject().apply { addProperty("name", "Legit Zpew"); addProperty("enabled", on.asBoolean && ew.isOn()); add("settings", moved) })
            coreChanged = true; changed = true
        }
        modules.mod("Legit Zpew")?.sets()?.let { if (it.renameKey("In Ice Fill", "In Puzzles")) changed = true }
        core()?.mod("Secrets")?.sets()?.let { s -> for ((key, old, new) in SECRET_COLOR_DEFAULTS) if (s[key]?.asStr().equals(old, true)) { s.addProperty(key, new); coreChanged = true } }
        core()?.let { c ->
            if (renameValues(c)) coreChanged = true
            modules.mod("Random Stuff")?.sets()?.let { rs ->
                c.mod("Auto Sprint")?.let { if (!rs.has("Auto Sprint")) { rs.addProperty("Auto Sprint", it.isOn()); changed = true } }
                c.mod("No Cursor Reset")?.let { cur -> if (!rs.has("No Cursor Reset")) { rs.addProperty("No Cursor Reset", cur.isOn()); cur.sets()["Unhook Timeout"]?.let { rs.add("Unhook Timeout", it) }; changed = true } }
            }
            if (renameMod(c, "LD WD Pet Keybinds", listOf("Menu Keybinds"))) coreChanged = true
        }
        modules.mod("Terminals")?.let { old ->
            val oldEnabled = old.isOn(true); val guis = ensure(modules, "Terminal GUIs", oldEnabled).sets(); val section = ensure(modules, "Terminal Section", oldEnabled).sets()
            for ((k, v) in old.sets().entrySet()) {
                val isSec = k in TERMINAL_SECTION_SPLIT_KEYS || k.startsWith("Gate Sound") || k.startsWith("Done Sound") || k.startsWith("Last Sound") || k == "Play Gate Sound" || k == "Play Done Sound" || k == "Play Last Sound"
                val target = if (isSec) section else guis; if (!target.has(k)) target.add(k, v.deepCopy())
            }
            modules.remove(old); val relinks = listOf("Terminals/" to "Terminal Section/")
            relinkHuds(modules, relinks); core()?.let { if (relinkHuds(it, relinks)) coreChanged = true }; changed = true
        }
        core()?.let { c ->
            c.mod("Spirit Bear")?.let { sb ->
                if (c.mod("M4") == null) {
                    sb.addProperty("name", "M4")
                    sb.sets().apply { renameKey("Spirit Bear", "Bear Timer"); remove("Highlight Spirit Bow"); remove("Spirit Bow Color") }
                    coreChanged = true
                }
            }
            for ((mod, pairs) in CORE_DRAGON_RENAMES) c.mod(mod)?.sets()?.let { if (it.renameKeys(pairs)) coreChanged = true }
        }
        if (renameValues(modules)) changed = true

        if (coreChanged && coreData != null) write(coreFile, coreData!!)
        if (changed) { Files.createDirectories(file.parent); write(file, modules) }
        return changed
    }

    private val SKIP_KEYBIND = setOf("Keybind")
    private val SN_SKIP_KEYS = setOf("Keybind", "Scoreboard", "Names", "Server ID", "Nametags")
    private val MODULE_RENAMES = listOf("BR Roles" to listOf("BR Waypoints 2"), "ADR" to listOf("Better PF"), "ADS" to listOf("P3 Sim Beta", "P3 Sim"), "Shadow Assassin" to listOf("Shadow Assassin Jump Hider", "World Border Click Fix"), "Legit Zpew" to listOf("Zpew"))
    private val SIMPLE_SETTING_RENAMES = listOf(
        "POV Previews" to mapOf("Sharing FPS" to "Sharing FPS ❗"),
        "Random Stuff" to mapOf("Hide Scoreboard Lines" to "Clean Scoreboard", "Skip Loading Screen" to "Clean Loading Screen", "Hide Numbers in Numbers" to "Hide Numbers' Numbers"),
        "Timers" to mapOf("Necron Drop" to "Necron DPS"), "Sub Splits" to mapOf("Blood Rush Sub Splits" to "BR Sub Split"),
        "Boss Dead" to mapOf("Title Time" to "Alert Time"),
    )
    private val CORE_DRAGON_RENAMES = listOf(
        "Wither Dragons" to mapOf("Aim Target" to "Terminator Aim Target", "Target Color" to "Terminator Aim Color", "Arrow Hits" to "My Arrow Hits", "Release Ding" to "Last Breath Ding", "Aim Marker" to "Last Breath Aim Marker", "Marker Color" to "Last Breath Marker Color", "Last Breath HUD" to "Last Breath Status"),
        "Storm Last Breath" to mapOf("Release Ding" to "Purple Release Ding", "Aim Marker" to "Purple Aim Marker", "Marker Color" to "Purple Marker Color"),
    )
    private val RS_FOLDS = listOf(Triple("Chat Hider", "Clean Chat", listOf("Log Hidden Lines")), Triple("Hub Nametag Stats", "Hub Nametag Stats", listOf("PB Floor", "Gap")))
    private val AETERNA_RENAMES = mapOf("Monitor-Hz Animations" to "Monitor-Hz Mobs", "Retained HUD Cache" to "HUD Caching", "Vanilla Inverted Crosshair" to "Inverted Crosshair", "Nametags Behind Walls" to "Wall Nametags", "Always Show Starred Mobs" to "Starred Mobs", "Peeked Nametag Edges" to "Peeked Edges", "Mob Movement Delay" to "Mob Smoothness")
    private val ZPEW_KEYS = "Etherwarp,0 Ping Etherwarp Sound,AOTE / AOTV,0 Ping AOTV Sound,Hyperion,0 Ping Hyperion Sound,In Puzzles,In Ice Fill,Debug Log,Capture Misses,Capture Hits".split(',')
    private val SECRET_WAYPOINT_KEYS = "Secret Waypoint Settings,Secret Waypoints,Chest Color,Item Color,Essence Color,Bat Color,Redstone Key Color,Lever Color,Secret Text,Hide Collected,Secret Through Walls".split(',')
    private val ITEM_HIGHLIGHT_KEYS = listOf("Far Color", "Fresh Color", "Ready Color")
    private val DEVICE_SECTIONS = listOf("Simon Says" to "Enable Simon Says", "Arrow Align" to "Enable Arrow Align", "Arrows Device" to "Enable Arrows Device")
    private val DEVICE_RENAMES = mapOf("Simon Says/Style" to "Box Style", "Simon Says/Party Message" to "Break Party Message", "Simon Says/Title" to "Break Title", "Simon Says/Sound" to "Break Sound", "Arrow Align/Block Wrong Clicks" to "Align Block Wrong Clicks", "Arrows Device/Depth check" to "Depth Check", "Arrows Device/Device complete alert" to "Device Complete Alert")
    private val DEVICE_DROPPED = setOf("Custom Sounds Dropdown", "Reset")
    private val TERMINAL_SECTIONS = listOf(Triple("Terminal Solver", "Enable Solver", true), Triple("Terminal Times", "Enable Times", true), Triple("Term Progress", "Enable Progress", false), Triple("Terminal Sounds", "Enable Sounds", true), Triple("Terminals Status", "Enable Status", true), Triple("Terminal Titles", "Enable Titles", true), Triple("Terminal Hitboxes", "Enable Hitboxes", false), Triple("Terminal Simulator", null, true))
    private val TERMINAL_RENAMES = mapOf("Normal Term Size" to "Vanilla Scale", "Term Size" to "Custom Size", "Slot gap" to "Slot Gap", "Terminal Times" to "Chat Times", "Terminal Splits" to "Section Splits", "Use Real Time" to "Real Time", "Show" to "Waypoints For", "Style" to "Waypoint Style", "Waypoint color" to "Waypoint Color", "Through Walls" to "Waypoints Through Walls", "Hide Default" to "Hide Default Names", "Ping" to "Simulator Ping")
    private val TERMINAL_SECTION_SPLIT_KEYS = "Times,Enable Times,Chat Times,Section Splits,Real Time,Two Decimals,Reset PBs,TerminalPBs,Progress,Enable Progress,Terminal Labels,Label Size,Chat Melody,Countdown,Terminal Progress,Simon Says Progress,Status,Enable Status,Term Info,Current Section,Section Progress,Color Progress,Waypoints,Waypoints For,Waypoint Style,Waypoint Color,Waypoints Through Walls,Terminal Numbers,Hide Default Names,Gate Warning,Enable Gate Warning,Tasks Left,Warning Duration,Gate Warning HUD,Gate Warning Sound,Done Warning,Enable Done Warning,Section 1,Section 2,Section 3,Section 4,Done Warning Duration,Done Warning HUD,Done Warning Sound,Last Warning,Enable Last Warning,Last Warning Duration,Last Warning HUD,Last Warning Sound,Titles,Enable Titles,Self Only,Hide Others,Hide At Pre4,Hide At SS,Title Duration,Use Subtitle,Replace Terminal,Replace Lever,Replace Device,Replace Gate,Phase Done,Progress Color,Custom Title,Hitboxes,Enable Hitboxes,Section Aiming,Section In Range,Section Out Of Range,Other Section Aiming,Other Section In Range,Other Section Out Of Range,Terminal Fill,Terminals Through Walls,Hitbox Numbers,Hitbox Number Size,Tracer,Tracer Role Set,Tracer Class,Tracer Color".split(',').toSet()
    private val TERMINAL_DROPPED = "Solver Functionality,Client Prediction,Resolve timeout,Click Prot Dropdown,First Click Prot,Server Lag,Lag Protection Ticks,Color Settings,Debug,Adopted Term Info Settings,Look,Simple Mode".split(',').toSet()
    private val LCM_COLOR_PAIRS = listOf("LCM Unopened Room" to "Unknown Room", "LCM Normal Room" to "Normal Room", "LCM Puzzle Room" to "Puzzle Room", "LCM Trap Room" to "Trap Room", "LCM Yellow Room" to "Champion Room", "LCM Blood Room" to "Blood Room", "LCM Entrance Room" to "Entrance Room", "LCM Fairy Room" to "Fairy Room", "LCM Rare Room" to "Rare Room", "LCM Background" to "Background Color", "LCM Border" to "Background Outline", "LCM Border Width" to "Outline Width", "LCM Own Marker" to "Own Marker Color")
    private val SECRET_COLOR_DEFAULTS = listOf(Triple("Chest Color", "#FFAA00FF", "#00FF00FF"), Triple("Item Color", "#5555FFFF", "#0000FFFF"), Triple("Essence Color", "#AA00AAFF", "#FF00FFFF"), Triple("Bat Color", "#55FF55FF", "#00FF96FF"), Triple("Redstone Key Color", "#FF5555FF", "#FF0000FF"))
    private val STORM_HITBOX_KEYS = listOf("Hitbox Seconds", "Hitbox Margins", "Pillar Outline", "Inside Color", "Outside Color")
    private val VISIBILITY_SWITCHES = mapOf(
        "Screen Tweaks" to "No Vignette,No Water Overlay,No Suffocation Overlay,Hide Potion Effect HUD,Hide Inventory Effects,No Fog,Fullbright,No Text Shadow,No Glass Pane Highlight,Hide Offhand Slot Background,Sidebar Colors,Dark Mode,Time Changer".split(','),
        "Render Cleanup" to "Hide Block Break Particles,Hide Smoke Particles,Hide Explosion Particles,Hide Entity Fire,Hide Fire Overlay,Disable Glowing,Hide Falling Blocks,Hide Lightning,Hide Experience Orbs,Hide Death Animation,Hide Dying Armor Stands,Hide Archer Passive,Hide Healer Fairy,Hide Soul Weaver,Hide Tentacle Head,Hide Players".split(','),
        "Chat Tweaks" to "Remove Chat Limit,Compact Chat,Hide Empty Messages,Compact Hoppity Messages,Copy On Right Click".split(','),
        "Tab Tweaks" to listOf("Remove Tab Ping", "Remove Useless Tab Heads"),
    )
    private val RS_VISIBILITY_SWITCHES = "Hide Dungeon Sheep,Hide Item Names,Hide Recipe Book,Hide Action Bar,Black Sky,Blur In GUI,No Enchant Glint,No Drop Animation,Clean Menus,Clean Loading Screen,Clean Scoreboard,Clean Chat".split(',')
    private val RS_VISIBILITY_OTHERS = listOf("Blur Strength", "Scoreboard: Hide Catacombs Location", "Scoreboard: Hide Time Elapsed", "Scoreboard: Hide Cleared %", "Log Hidden Lines")
    private val PHASE_TIMERS_SWITCHES = listOf("Maxor Tick Timer", "Storm Timer", "Term Start Timer", "Goldor Timer")
    private val TIMERS_HUDS = "Clear Countdown,Portal Text,Exit Core Text,Maxor Move,Crystal Spawn,Purple Pad,Giga Lightning,Storm Death Time,Section Time,Necron DPS,Tac Insertion".split(',')
    private val CORE_TICK_TIMERS_KEYS = listOf("Fire Freeze Hud", "Display in Ticks", "Display Symbol", "Show Prefix")
    private val TIMERS_KEYS = mapOf("Boss Enter Timer" to "Clear Countdown", "Portal Text" to "Portal Text", "Portal Chime" to "Portal Chime")
    private val HEALTH_MANA_BAR_KEYS = listOf("Health Bar HUD", "Health Bar Width", "Health Bar Height", "Mana Bar HUD", "Mana Bar Width", "Mana Bar Height")
    private val HEALTH_MANA_KEYS = listOf("Hide Health/Mana Above %", "Threshold") + HEALTH_MANA_BAR_KEYS
    private val POV_SHOW_IN = mapOf("ONLY_IN_BLOOD_RUSH" to "Only In Blood Rush", "ONLY_IN_BOSS" to "Only In Boss", "ONLY_IN_GOLDOR" to "Only In Goldor")

    private fun recoreKey(key: String) = if (key == "Core Leap Highlight" || !key.startsWith("Core ")) key else key.removePrefix("Core ")
    private fun renameMod(list: JsonArray, target: String, olds: List<String>): Boolean {
        if (list.mod(target) != null) return false
        for (old in olds) list.mod(old)?.let { it.addProperty("name", target); return true }
        return false
    }
    private fun relinkHuds(list: JsonArray, pairs: List<Pair<String, String>>): Boolean {
        var changed = false
        for (m in list) {
            val s = (m as? JsonObject)?.getAsJsonObject("settings") ?: continue
            for ((_, v) in s.entrySet()) {
                val hud = v as? JsonObject ?: continue
                val link = hud["link"]?.asStr() ?: continue
                for ((from, to) in pairs) if (link.startsWith(from)) { hud.addProperty("link", to + link.removePrefix(from)); changed = true; break }
            }
        }
        return changed
    }
    private fun JsonObject.copyTo(dst: JsonObject, overwrite: Boolean = false, skip: Set<String> = emptySet()) {
        for ((k, v) in entrySet()) if (k !in skip && (overwrite || !dst.has(k))) dst.add(k, v)
    }
    private inline fun JsonObject.copyDisableOff(dst: JsonObject, on: Boolean, skip: Set<String>, shouldDisableBool: (String) -> Boolean) {
        for ((k, v) in entrySet()) {
            if (k in skip || dst.has(k)) continue
            val copy = v.deepCopy().also { if (!on && it.isJsonObject) it.asJsonObject.addProperty("enabled", false) }
            if (!on && copy.isJsonPrimitive && copy.asJsonPrimitive.isBoolean && shouldDisableBool(k)) dst.addProperty(k, false) else dst.add(k, copy)
        }
    }
    private fun JsonObject.renameKey(old: String, new: String): Boolean { val v = remove(old) ?: return false; if (!has(new)) add(new, v); return true }
    private fun JsonObject.renameKeys(map: Map<String, String>): Boolean { var c = false; for ((o, n) in map) if (renameKey(o, n)) c = true; return c }
    private fun JsonArray.mod(name: String): JsonObject? = firstOrNull { it.isJsonObject && it.asJsonObject["name"]?.asString == name }?.asJsonObject
    private fun JsonObject.sets(): JsonObject = getAsJsonObject("settings") ?: JsonObject().also { add("settings", it) }
    private fun JsonObject?.isOn(default: Boolean = false) = this?.get("enabled")?.asBoolean ?: default
    private fun JsonElement?.asStr() = if (this != null && isJsonPrimitive) asString else null
    private fun JsonElement?.asBoolOr(default: Boolean = false) = if (this != null && isJsonPrimitive) asBoolean else default
    private fun write(file: Path, json: JsonArray) {
        val tmp = file.resolveSibling("${file.fileName}.tmp")
        Files.writeString(tmp, GsonBuilder().setPrettyPrinting().create().toJson(json))
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }
}
