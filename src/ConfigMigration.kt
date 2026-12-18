package com.engineerclient



import com.google.gson.GsonBuilder

import com.google.gson.JsonArray

import com.google.gson.JsonObject

import com.google.gson.JsonParser

import java.nio.file.Files

import java.nio.file.Path

import java.nio.file.StandardCopyOption



// Pure file I/O; testable w/o game.

object ConfigMigration {

    // Settings/files dir name; promote.sh rewrites to "adm" for public build.

    private const val NAME = "engineerclient"

    private const val OLD = "engineerclient"



    // Public build = ADM (ex-Engineer Client): first start moves EC settings json + config/<OLD>/ (ADR runs, P3 Sim saves, stats) to NAME, before anything reads them. No-op when NAME==OLD.

    fun rename(gameDir: Path) {

        if (NAME == OLD) return

        val addons = gameDir.resolve("config").resolve("adm").resolve("addons")

        val oldJson = addons.resolve("$OLD.json")

        val newJson = addons.resolve("$NAME.json")

        // Via temp file: half-written copy would pass run-once check, never repaired.

        if (Files.exists(oldJson) && !Files.exists(newJson)) {

            val tmp = newJson.resolveSibling(newJson.fileName.toString() + ".tmp")

            Files.copy(oldJson, tmp, StandardCopyOption.REPLACE_EXISTING)

            Files.move(tmp, newJson, StandardCopyOption.ATOMIC_MOVE)

        }

        val oldDir = gameDir.resolve("config").resolve(OLD)

        val newDir = gameDir.resolve("config").resolve(NAME)

        moveDir(oldDir, newDir)

    }



    // AdmMod, the earlier client entrypoint, creates config/<NAME>/ before rename runs, so a plain move would never happen: merge entry by entry, never overwriting.

    internal fun moveDir(oldDir: Path, newDir: Path) {

        if (!Files.isDirectory(oldDir)) return

        if (!Files.exists(newDir)) { Files.move(oldDir, newDir); return }

        val entries = Files.list(oldDir).use { it.toList() }

        for (entry in entries) {

            val target = newDir.resolve(entry.fileName.toString())

            if (!Files.exists(target)) Files.move(entry, target)

        }

        if (Files.list(oldDir).use { it.findAny().isEmpty }) Files.delete(oldDir)

    }



    // old Mob Smoothness enum names / labels that now mean Server Rate (pinned by ConfigMigrationTest)
    val MOB_SMOOTHNESS_FASTER = setOf("BALANCED", "LOWEST", "Balanced", "Snappy")

    private val VALUE_RENAMES = mapOf("ODIN" to "DEFAULT", "NOAM" to "CLASSIC", "DEVONIAN" to "CHROMA")
    private val RENAMED_VALUE_KEYS = mapOf("Sorting" to "DEFAULT", "Room Prediction" to "BASIC", "Overlay Style" to "CLASSIC", "Scheme" to null)

    fun enumValue(saved: String) = VALUE_RENAMES[saved] ?: saved

    private fun renameValues(list: JsonArray): Boolean {
        var c = false
        for (m in list.filterIsInstance<JsonObject>()) {
            val s = m.getAsJsonObject("settings") ?: continue
            for ((key, coreTo) in RENAMED_VALUE_KEYS) {
                val v = s[key]?.takeIf { it.isJsonPrimitive }?.asString ?: continue
                val to = (if (v == "ODIN") coreTo else null) ?: VALUE_RENAMES[v]?.takeIf { v != "ODIN" } ?: continue
                s.addProperty(key, to); c = true
            }
        }
        return c
    }

    // One-time renames/folds in <coreDir>/addons/engineerclient.json before ADM reads it. Each gated on target missing -> runs once (old key removed). true = rewritten.
    fun run(coreDir: Path): Boolean {

        val file = coreDir.resolve("addons").resolve("engineerclient.json")

        val coreFile = coreDir.resolve("adm-config.json")

        if (!Files.exists(file)) return false

        val modules = JsonParser.parseString(Files.readString(file)).asJsonArray

        fun ensure(name: String) = module(modules, name) ?: JsonObject().apply {

            addProperty("name", name); addProperty("enabled", true); add("settings", JsonObject())

        }.also { modules.add(it) }

        var changed = false



        module(modules, "BR Waypoints 2")?.let {

            if (module(modules, "BR Roles") == null) { it.addProperty("name", "BR Roles"); changed = true }

        }



        module(modules, "Better PF")?.let {

            if (module(modules, "ADR") == null) { it.addProperty("name", "ADR"); changed = true }

        }

        // P3 Sim -> P3 Sim Beta -> ADS (Advanced Dungeon Simulator); settings kept.

        for (old in listOf("P3 Sim Beta", "P3 Sim")) module(modules, old)?.let {

            if (module(modules, "ADS") == null) { it.addProperty("name", "ADS"); changed = true }

        }



        for (old in listOf("Shadow Assassin Jump Hider", "World Border Click Fix")) module(modules, old)?.let {

            if (module(modules, "Shadow Assassin") == null) { it.addProperty("name", "Shadow Assassin"); changed = true }

        }



        // Zpew -> Legit Zpew; settings kept.

        module(modules, "Zpew")?.let {

            if (module(modules, "Legit Zpew") == null) { it.addProperty("name", "Legit Zpew"); changed = true }

        }

        // Legit Zpew's Teleport -> AOTE / AOTV + Hyperion, both get its value.

        module(modules, "Legit Zpew")?.let {

            val s = settings(it)

            val old = s.remove("Teleport") ?: return@let

            for (k in listOf("AOTE / AOTV", "Hyperion")) if (!s.has(k)) s.add(k, old)

            changed = true

        }



        // Gate Warning HUD shared dropdown's name -> warning couldn't be enabled.
        module(modules, "Terminals")?.let {
            val s = settings(it)
            val hud = s["Gate Warning"]?.takeIf { it.isJsonObject }?.asJsonObject ?: return@let
            s.remove("Gate Warning")
            hud.addProperty("enabled", true)
            if (!s.has("Gate Warning HUD")) s.add("Gate Warning HUD", hud)
            s.addProperty("Enable Gate Warning", true)
            changed = true
        }



        // Same for Done Warning.
        module(modules, "Terminals")?.let {
            val s = settings(it)
            val hud = s["Done Warning"]?.takeIf { it.isJsonObject } ?: return@let
            s.remove("Done Warning")
            if (!s.has("Done Warning HUD")) s.add("Done Warning HUD", hud)
            changed = true
        }



        // Goldor In Death Ticks + Goldor Tick Up -> Goldor Count.
        module(modules, "Tick Timers")?.let {
            val s = settings(it)
            val ticks = s.remove("Goldor In Death Ticks") ?: return@let
            val up = s.remove("Goldor Tick Up")?.asBoolean == true
            if (!s.has("Goldor Count")) s.addProperty("Goldor Count", if (!ticks.asBoolean) "PHASE" else if (up) "UP" else "DOWN")
            changed = true
        }



        // Dungeon Breaker Torch Guard + ADM Breaker Display -> Dungeonbreaker's Torch Guard / Charges Display.

        run {

            val tg = module(modules, "Dungeon Breaker Torch Guard")

            val core = if (Files.exists(coreFile)) JsonParser.parseString(Files.readString(coreFile)).asJsonArray else null

            val bd = core?.let { module(it, "Breaker Display") }

            if (tg == null && bd == null) return@run

            if (module(modules, "Dungeonbreaker") == null) {

                val tgOn = tg?.get("enabled")?.asBoolean ?: false

                val bdOn = bd?.get("enabled")?.asBoolean ?: false

                val s = settings(ensure("Dungeonbreaker").also { it.addProperty("enabled", tgOn || bdOn) })

                s.addProperty("Torch Guard", tgOn)

                s.addProperty("Charges Display", bdOn)

                bd?.let { for ((k, v) in settings(it).entrySet()) if (!s.has(k)) s.add(k, v) }

            }

            tg?.let { modules.remove(it) }

            if (core != null && bd != null) { core.remove(bd); write(coreFile, core) }

            changed = true

        }



        // ADS Shortbow Cooldown -> Shortbow Shot Cooldown; 2 (wrong default 2026-10-07, shot every 2t) -> recorded 5, else kept.

        module(modules, "ADS")?.let(::settings)?.let { ads ->

            val old = ads.remove("Shortbow Cooldown") ?: return@let

            changed = true

            if (!ads.has("Shortbow Shot Cooldown") && old.isJsonPrimitive && old.asDouble != 2.0) ads.add("Shortbow Shot Cooldown", old)

        }



        // ADR Private Runs -> Unlisted Runs (2026-10-30, ADM 1.0.10); marks ADR.checkUnlisted's once-per-install restore done.

        module(modules, "ADR")?.let(::settings)?.let { adr ->

            val old = adr.remove("Private Runs") ?: return@let

            changed = true

            if (adr.has("Unlisted Runs")) return@let

            adr.add("Unlisted Runs", old)

            adr.addProperty("Unlisted Runs Checked", true)

        }



        // Dupe Class Warning -> Class Warning's Duplicate Class; on only if it was.
        module(modules, "Dupe Class Warning")?.let { dupe ->
            val dupes = dupe["enabled"]?.asBoolean ?: false
            val solo = module(modules, "Class Warning")?.get("enabled")?.asBoolean ?: false
            if (dupes || solo) {
                val warning = ensure("Class Warning")
                warning.addProperty("enabled", true)
                val to = settings(warning)
                for ((k, v) in settings(dupe).entrySet()) if (!solo || !to.has(k)) to.add(k, v)
                to.addProperty("Solo M7 Archer", solo)
                to.addProperty("Solo F7 Mage", solo)
                to.addProperty("Duplicate Class", dupes)
            }
            modules.remove(dupe)
            changed = true
        }

        // POV Previews' Sharing FPS -> Sharing FPS ❗ (2026-11-11); value kept.

        module(modules, "POV Previews")?.let(::settings)?.let { pov ->

            val old = pov.remove("Sharing FPS") ?: return@let

            changed = true

            if (!pov.has("Sharing FPS ❗")) pov.add("Sharing FPS ❗", old)

        }



        module(modules, "Random Stuff")?.let(::settings)?.let { rs ->

            for ((old, new) in RANDOM_STUFF_RENAMES) rs.remove(old)?.let { if (!rs.has(new)) rs.add(new, it); changed = true }

        }



        // Modules folded into Random Stuff settings: on/off + settings kept, module entry removed.

        fun fold(name: String, enabledKey: String, keys: Map<String, String>) {

            val old = module(modules, name) ?: return

            val rs = settings(ensure("Random Stuff"))

            if (!rs.has(enabledKey)) rs.addProperty(enabledKey, old["enabled"]?.asBoolean ?: true)

            val from = settings(old)

            for ((k, to) in keys) from[k]?.let { if (!rs.has(to)) rs.add(to, it) }

            modules.remove(old)

            changed = true

        }

        fold("Chat Hider", "Clean Chat", mapOf("Log Hidden Lines" to "Log Hidden Lines"))

        fold("Hub Nametag Stats", "Hub Nametag Stats", mapOf("PB Floor" to "PB Floor", "Gap" to "Gap"))



        val own = coreDir.parent.resolve(NAME)

        if (Files.isDirectory(own.resolve("betterpf")) && !Files.exists(own.resolve("adr"))) Files.move(own.resolve("betterpf"), own.resolve("adr"))



        module(modules, "Random Stuff")?.let { rs ->

            val from = settings(rs)

            val moved = HEALTH_MANA_KEYS.filter { from.has(it) }

            if (moved.isEmpty() || module(modules, "Health & Mana") != null) return@let

            val to = settings(ensure("Health & Mana").also { it.addProperty("enabled", rs["enabled"]?.asBoolean ?: true) })

            for (k in moved) to.add(k, from.remove(k))

            changed = true

        }



        module(modules, "Random Stuff")?.let { rs ->

            val from = settings(rs)

            val moved = TIMERS_KEYS.filterKeys { from.has(it) }

            if (moved.isEmpty() || module(modules, "Timers") != null) return@let

            val to = settings(ensure("Timers").also { it.addProperty("enabled", rs["enabled"]?.asBoolean ?: true) })

            for ((old, new) in moved) to.add(new, from.remove(old))

            changed = true

        }



        // Agro Leaderboard -> Agro Sphere; list gone, so on only if Sphere Mode was.

        module(modules, "Agro Leaderboard")?.let {

            if (module(modules, "Agro Sphere") != null) return@let

            val s = settings(it)

            val sphere = s.remove("Sphere Mode")?.takeIf { v -> v.isJsonPrimitive }?.asBoolean ?: true

            s.remove("Agro Leaderboard")

            it.addProperty("name", "Agro Sphere")

            it.addProperty("enabled", (it["enabled"]?.asBoolean ?: true) && sphere)

            changed = true

        }



        // BR Roles' Doorer Kills checkbox -> Door Kills choice (on=Always, off=Never).

        module(modules, "BR Roles")?.let(::settings)?.let { br ->

            val old = br.remove("Doorer Kills") ?: return@let

            if (!br.has("Door Kills")) br.addProperty("Door Kills", if (old.isJsonPrimitive && old.asBoolean) "ALWAYS" else "NEVER")

            changed = true

        }

        // Aeterna -> Render Engine: keep enabled, migrate renamed settings.
        module(modules, "Aeterna")?.let { mod ->
            if (module(modules, "Render Engine") != null) return@let
            mod.addProperty("name", "Render Engine")
            val s = settings(mod)
            // "Monitor-Hz Animations" (RefreshRatePacer) no longer exists: dropped, not renamed into an orphan key
            s.remove("Monitor-Hz Animations")
            val renames = listOf(
                "Retained HUD Cache" to "HUD Caching",
                "Vanilla Inverted Crosshair" to "Inverted Crosshair",
                "Nametags Behind Walls" to "Wall Nametags",
                "Always Show Starred Mobs" to "Starred Mobs",
                "Peeked Nametag Edges" to "Peeked Edges",
                "Mob Movement Delay" to "Mob Smoothness",
            )
            for ((oldKey, newKey) in renames) {
                s.remove(oldKey)?.let { if (!s.has(newKey)) s.add(newKey, it) }
            }
            // "Virtual Menu Cursor" (and the "Menu Cursor" selector it became, never read) no longer exist: dropped, not renamed
            s.remove("Virtual Menu Cursor")
            changed = true
        }



        // Render Engine Mob Smoothness: Balanced (2 ticks for every mob) / Snappy (1 tick, stop-go between packets) -> Server Rate
        // (each mob type's measured packet gap, never shorter). Runs whenever an old value is present.
        module(modules, "Render Engine")?.let(::settings)?.let { s ->
            val v = s["Mob Smoothness"]?.takeIf { it.isJsonPrimitive }?.asString ?: return@let
            if (v in MOB_SMOOTHNESS_FASTER) {
                s.addProperty("Mob Smoothness", "SERVER_RATE")
                changed = true
            }
        }

        // Timers' Necron Drop -> Necron DPS; HUD keeps position, on/off.

        module(modules, "Timers")?.let(::settings)?.let { t ->

            val old = t.remove("Necron Drop") ?: return@let

            if (!t.has("Necron DPS")) t.add("Necron DPS", old)

            changed = true

        }

        // Boss Dead's Title Time -> Alert Time; title became a HUD.
        module(modules, "Boss Dead")?.let(::settings)?.let { t ->
            val old = t.remove("Title Time") ?: return@let
            if (!t.has("Alert Time")) t.add("Alert Time", old)
            changed = true
        }



        // Sub Splits' Blood Rush Sub Splits HUD -> BR Sub Split.

        module(modules, "Sub Splits")?.let(::settings)?.let { sub ->

            val old = sub.remove("Blood Rush Sub Splits") ?: return@let

            if (!sub.has("BR Sub Split")) sub.add("BR Sub Split", old)

            changed = true

        }



        // Storm Phase crush hitbox -> Sub Splits' Show Crush Info (+ hitbox settings); on only if Storm Phase was.

        module(modules, "Storm Phase")?.let { sp ->

            val from = settings(sp)

            val moved = STORM_HITBOX_KEYS.filter { from.has(it) }

            val sub = settings(ensure("Sub Splits"))

            if (sub.has("Show Crush Info")) return@let

            val hitbox = from.remove("Crush Hitbox")?.takeIf { it.isJsonPrimitive }?.asBoolean ?: true

            sub.addProperty("Show Crush Info", (sp["enabled"]?.asBoolean ?: true) && hitbox)

            for (k in moved) from.remove(k).let { if (!sub.has(k)) sub.add(k, it) }

            changed = true

        }



        // Sub Splits detail "Off" (hid HUD) -> HUD off + level Compact; "Extreme" -> "Debug".

        module(modules, "Sub Splits")?.let(::settings)?.let { sub ->

            for ((key, value) in sub.entrySet().toList()) {

                if (!key.endsWith(" Detail") || !value.isJsonPrimitive) continue

                when (value.asString) {

                    "Extreme" -> { sub.addProperty(key, "Debug"); changed = true }

                    "Off" -> {

                        sub.addProperty(key, "Compact")

                        sub[key.removeSuffix(" Detail") + " Sub Splits"]?.takeIf { it.isJsonObject }?.asJsonObject?.addProperty("enabled", false)

                        changed = true

                    }

                }

            }

        }



        // POV Previews' Show In choice -> Only In checkbox per place (Everywhere: none ticked).

        module(modules, "POV Previews")?.let(::settings)?.let { pov ->

            val old = pov.remove("Show In") ?: return@let

            changed = true

            val key = POV_SHOW_IN[old.takeIf { it.isJsonPrimitive }?.asString] ?: return@let

            if (!pov.has(key)) pov.addProperty(key, true)

        }



        // Term Info removed: HUD -> ADM Terminals Status (on where ours was and ADM's wasn't), Section Time -> Timers HUD (on only if Section Times was), Core* -> Recore (minus "Core ").

        module(modules, "Term Info")?.let { ti ->

            val on = ti["enabled"]?.asBoolean ?: true

            val from = settings(ti)

            fun hud(key: String) = from[key]?.takeIf { it.isJsonObject }?.asJsonObject

            fun bool(key: String, fallback: Boolean) = from[key]?.takeIf { it.isJsonPrimitive }?.asBoolean ?: fallback



            if (module(modules, "Recore") == null) {

                val recore = settings(ensure("Recore"))

                for ((k, v) in from.entrySet()) if (k.startsWith("Core ")) recore.add(recoreKey(k), v)

                if (!on) recore.addProperty("Core Leap Highlight", false)

            }



            val timers = settings(ensure("Timers"))

            if (!timers.has("Section Time")) hud("Section Time")?.deepCopy()?.let {

                it.addProperty("enabled", on && bool("Section Times", true) && (it["enabled"]?.asBoolean ?: true))

                timers.add("Section Time", it)

            }

            from["Section Time Seconds"]?.let { if (!timers.has("Section Time Seconds")) timers.add("Section Time Seconds", it) }



            if (Files.exists(coreFile)) {

                val core = JsonParser.parseString(Files.readString(coreFile)).asJsonArray

                val ts = module(core, "Terminals Status")

                    ?: JsonObject().apply { addProperty("name", "Terminals Status"); addProperty("enabled", false) }.also { core.add(it) }

                val tss = settings(ts)

                val ours = hud("Term Info")?.takeIf { on && it["enabled"]?.asBoolean != false }

                if (!tss.has("Look")) tss.addProperty("Look", if (ours != null) "ADM" else "ODIN")

                if (!tss.has("Simple Mode")) tss.addProperty("Simple Mode", bool("Simple Mode", false))

                // Ours showing, ADM's not -> ADM's on at our position.

                val coresShowing = ts["enabled"]?.asBoolean == true && tss["Term Info"]?.takeIf { it.isJsonObject }?.asJsonObject?.get("enabled")?.asBoolean == true

                if (ours != null && !coresShowing) {

                    ts.addProperty("enabled", true)

                    tss.add("Term Info", ours.deepCopy())

                }

                write(coreFile, core)

            }

            modules.remove(ti)

            changed = true

        }



        // Sub Splits' Core Leap Highlight + Paste Last In Core -> Recore (on if either used).

        module(modules, "Sub Splits")?.let { ss ->

            val sub = settings(ss)

            val keys = sub.keySet().filter { it.startsWith("Core ") || it == "Paste Last In Core" }

            if (keys.isEmpty()) return@let

            fun bool(key: String, fallback: Boolean) = sub[key]?.takeIf { it.isJsonPrimitive }?.asBoolean ?: fallback

            val subOn = ss["enabled"]?.asBoolean ?: true

            // Made by Term Info move above (pre-Sub-Splits install) or Recore itself: keep.

            val recore = module(modules, "Recore") ?: ensure("Recore").also {

                it.addProperty("enabled", subOn && (bool("Core Leap Highlight", true) || bool("Paste Last In Core", false)))

                if (!subOn) settings(it).addProperty("Core Leap Highlight", false)

            }

            val to = settings(recore)

            for (k in keys) sub.remove(k).let { if (!to.has(recoreKey(k))) to.add(recoreKey(k), it) }

            changed = true

        }



        if (Files.exists(coreFile)) {

            val core = JsonParser.parseString(Files.readString(coreFile)).asJsonArray

            fun copy(from: String, to: String, keys: List<String>) {

                val src = module(core, from)?.let(::settings) ?: return

                if (keys.none { src.has(it) }) return

                val dst = settings(ensure(to))

                if (keys.any { dst.has(it) }) return

                for (k in keys) src[k]?.let { dst.add(k, it) }

                changed = true

            }

            // Player Display's HP/Mana Bar HUDs (ADM config) -> Health & Mana, which now provides them.
            copy("Player Display", "Health & Mana", listOf("Health Bar HUD", "Health Bar Width", "Health Bar Height", "Mana Bar HUD", "Mana Bar Width", "Mana Bar Height"))



            // Old EC Splits HUD on -> ADM Splits Look=ENGINEER_SPLITS (ADM config); look settings read once they exist (SplitsLook.install).
            val oldSplitsHud = module(modules, "Sub Splits")?.let(::settings)?.get("Splits")

            val used = oldSplitsHud?.takeIf { it.isJsonObject }?.asJsonObject?.get("enabled")?.asBoolean == true

            val coreSplits = module(core, "Splits")?.let(::settings)

            if (used && coreSplits != null && !coreSplits.has("Look")) {

                coreSplits.addProperty("Look", "ENGINEER_SPLITS")

                write(coreFile, core)

                changed = true

            }

        }



        // EC Terminals Status removed (2026-11-06); ADM's own (core-config.json) is a different module.

        val gone = module(modules, "Terminals Status")

        if (gone != null) { modules.remove(gone); changed = true }



        // Sound Manager + Mono Audio -> Sounds: on if either; volumes only from enabled Sound Manager.

        val soundManager = module(modules, "Sound Manager")

        val monoAudio = module(modules, "Mono Audio")

        if ((soundManager != null || monoAudio != null) && module(modules, "Sounds") == null) {

            val smOn = soundManager?.get("enabled")?.asBoolean == true

            val monoOn = monoAudio?.get("enabled")?.asBoolean == true

            val to = settings(ensure("Sounds").also { it.addProperty("enabled", smOn || monoOn) })

            to.addProperty("Mono Audio", monoOn)

            if (smOn) soundManager?.let(::settings)?.get("Volumes")?.let { to.add("Volumes", it) }

            soundManager?.let(modules::remove)

            monoAudio?.let(modules::remove)

            changed = true

        }



        // Name Changer, Server ID Hider, Nametag Tweaks -> Scoreboard and Nametags; on if any.

        run {

            val names = module(modules, "Name Changer")

            val server = module(modules, "Server ID Hider")

            val tags = module(modules, "Nametag Tweaks")

            if (listOf(names, server, tags).all { it == null } || module(modules, "Scoreboard and Nametags") != null) return@run

            fun on(m: JsonObject?) = m?.get("enabled")?.asBoolean == true

            val to = settings(ensure("Scoreboard and Nametags").also { it.addProperty("enabled", on(names) || on(server) || on(tags)) })

            to.addProperty("Name Changer", on(names))

            to.addProperty("Server ID Hider", on(server))

            for (m in listOf(names, server)) m?.let(::settings)?.entrySet()?.forEach { (k, v) -> if (k != "Keybind") to.add(k, v) }

            if (on(tags)) settings(tags!!).entrySet().forEach { (k, v) -> if (k != "Keybind") to.add(k, v) }

            listOfNotNull(names, server, tags).forEach(modules::remove)

            changed = true

        }



        // Goldor Helper -> Positional Messages; Melody Alert -> Melody Message; Current Section + Section Progress -> Terminals Status (turned on, waypoints off, if it was off).

        module(modules, "Goldor Helper")?.let { gh ->

            if (module(modules, "Positional Messages") != null) return@let

            val on = gh.get("enabled")?.asBoolean == true

            val from = settings(gh)

            if (Files.exists(coreFile)) {

                val core = JsonParser.parseString(Files.readString(coreFile)).asJsonArray

                fun host(name: String) = module(core, name) ?: JsonObject().apply { addProperty("name", name); addProperty("enabled", false); add("settings", JsonObject()) }.also { core.add(it) }

                fun hud(key: String) = from.get(key)?.deepCopy()?.also { if (!on && it.isJsonObject) it.asJsonObject.addProperty("enabled", false) }

                val melody = host("Melody Message")

                hud("Melody Alert")?.let { settings(melody).add("Melody Alert", it) }

                if (on && melody.get("enabled")?.asBoolean != true) melody.addProperty("enabled", true)

                val ts = host("Terminals Status")

                val ts2 = settings(ts)

                for (k in listOf("Current Section", "Section Progress")) hud(k)?.let { ts2.add(k, it) }

                from.get("Color Progress")?.let { ts2.add("Color Progress", it) }

                if (on && ts.get("enabled")?.asBoolean != true) { ts.addProperty("enabled", true); ts2.addProperty("Waypoints", false); (ts2.get("Term Info") as? JsonObject)?.addProperty("enabled", false) }

                write(coreFile, core)

            }

            for (k in listOf("Melody Alert", "Current Section", "Section Progress", "Color Progress")) from.remove(k)

            gh.addProperty("name", "Positional Messages")

            changed = true

        }



        // Freeze Display -> Lag Warning, HUD too.

        module(modules, "Freeze Display")?.let { fd ->

            if (module(modules, "Lag Warning") != null) return@let

            fd.addProperty("name", "Lag Warning")

            settings(fd).remove("Freeze Display")?.let { settings(fd).add("Lag Warning", it) }

            changed = true

        }



        // POV Previews -> Leap Menu section; switch = Show POV Previews.

        module(modules, "POV Previews")?.let { pov ->

            if (!Files.exists(coreFile)) return@let

            val core = JsonParser.parseString(Files.readString(coreFile)).asJsonArray

            val leap = module(core, "Leap Menu") ?: JsonObject().apply { addProperty("name", "Leap Menu"); addProperty("enabled", false) }.also { core.add(it) }

            val to = settings(leap)

            if (to.has("Show POV Previews")) return@let

            to.addProperty("Show POV Previews", pov.get("enabled")?.asBoolean == true)

            for ((k, v) in settings(pov).entrySet()) if (k != "Keybind" && !to.has(k)) to.add(k, v)

            write(coreFile, core)

        }



        // Highlight -> Mob Highlight.

        if (Files.exists(coreFile)) {

            val core = JsonParser.parseString(Files.readString(coreFile)).asJsonArray

            val old = module(core, "Highlight")

            if (old != null && module(core, "Mob Highlight") == null) { old.addProperty("name", "Mob Highlight"); write(coreFile, core) }

        }

        // Spirit Bear -> M4: its HUD becomes Bear Timer; the bow highlight is gone.
        if (Files.exists(coreFile)) {
            val core = JsonParser.parseString(Files.readString(coreFile)).asJsonArray
            val old = module(core, "Spirit Bear")
            if (old != null && module(core, "M4") == null) {
                old.addProperty("name", "M4")
                val s = settings(old)
                s.remove("Spirit Bear")?.let { s.add("Bear Timer", it) }
                s.remove("Highlight Spirit Bow"); s.remove("Spirit Bow Color")
                write(coreFile, core)
            }
        }

        // M4 -> its own panel, one module per feature; HUD ids "M4/<hud>" move with them.
        if (Files.exists(coreFile)) {
            val core = JsonParser.parseString(Files.readString(coreFile)).asJsonArray
            val old = module(core, "M4")
            if (old != null && module(core, "Bear Timer") == null) {
                val on = old.get("enabled")?.takeIf { it.isJsonPrimitive }?.asBoolean ?: false
                val s = settings(old)
                val split = linkedMapOf(
                    "Bear Timer" to listOf("Bear Timer", "Show Alive"),
                    "M4 Waypoints" to listOf("Waypoint Style", "Bear Spot", "Bear Spot Only On Mage", "Bow Spot", "Bow Spot Only On Tank", "Leaf", "Decoy Spot", "Cave Spot", "Spawn Spots"),
                    "M4 Highlight" to listOf("Highlight Style", "Highlight Thorn", "Thorn Color", "Highlight Spirit Bear", "Spirit Bear Color", "Highlight Animals", "Hold Color", "Hold Color Value", "One Tap Color", "One Tap Color Value", "Hide Highlighted Mobs"),
                    "Stun Timer" to listOf("Stun Timer", "Stun Helper", "Only On Healer"),
                    "Rabbits" to listOf("Rabbit Countdown", "Hutches"),
                    "M4 Titles" to listOf("Hide Default Titles", "Kill Title", "Last Kills Title", "Last Kills At", "Stop Title", "Miss Title", "Title Time"),
                    "Mob Counter" to listOf("Mob Counter", "Overkill Counter"),
                    "Block Overkill" to listOf("Block Melee", "Block Wither Impact"),
                )
                val hudOwner = mapOf("Bear Timer" to "Bear Timer", "Stun Timer" to "Stun Timer", "Rabbit Countdown" to "Rabbits", "Mob Counter" to "Mob Counter", "Overkill Counter" to "Mob Counter")
                for ((name, keys) in split) {
                    val moved = JsonObject()
                    for (k in keys) s.get(k)?.let { moved.add(k, it) }
                    core.add(JsonObject().apply { addProperty("name", name); addProperty("enabled", on); add("settings", moved) })
                }
                fun flag(key: String) = s.get(key)?.takeIf { it.isJsonPrimitive }?.asBoolean ?: false
                for ((name, key) in listOf("Hide Crowd" to "Hide Crowd", "Hide Spirit Tags" to "Hide Animal Name Tags"))
                    core.add(JsonObject().apply { addProperty("name", name); addProperty("enabled", on && flag(key)); add("settings", JsonObject()) })
                core.remove(old)
                fun relink(e: com.google.gson.JsonElement) {
                    if (e.isJsonArray) e.asJsonArray.forEach(::relink)
                    if (!e.isJsonObject) return
                    val o = e.asJsonObject
                    o.get("link")?.takeIf { it.isJsonPrimitive }?.asString?.let { l ->
                        val hud = l.removePrefix("M4/")
                        if (l.startsWith("M4/")) hudOwner[hud]?.let { o.addProperty("link", "$it/$hud") }
                    }
                    for ((_, v) in o.entrySet()) relink(v)
                }
                relink(core)
                write(coreFile, core)
            }
        }



        // Puzzle Solvers -> Puzzles; Creeper Beams Ding + Puzzle Overlay become its settings.

        if (Files.exists(coreFile)) {

            val core = JsonParser.parseString(Files.readString(coreFile)).asJsonArray

            var coreChanged = false

            val old = module(core, "Puzzle Solvers")

            if (old != null && module(core, "Puzzles") == null) { old.addProperty("name", "Puzzles"); coreChanged = true }

            val ding = module(modules, "Creeper Beams Ding")

            val overlay = module(modules, "Puzzle Overlay")

            if (ding != null || overlay != null) {

                val puzzles = module(core, "Puzzles") ?: JsonObject().apply { addProperty("name", "Puzzles"); addProperty("enabled", true) }.also { core.add(it) }

                val to = settings(puzzles)

                ding?.let { d ->

                    to.addProperty("Creeper Beams Ding", d.get("enabled")?.asBoolean == true)

                    for ((k, v) in settings(d).entrySet()) when (k) {

                        "Keybind" -> {}

                        "Remove Creeper Hurt", "Remove Explosion" -> to.add(k, v)

                        else -> to.add("Ding $k", v)

                    }

                    modules.remove(d)

                }

                overlay?.let { o ->

                    val on = o.get("enabled")?.asBoolean == true

                    for ((k, v) in settings(o).entrySet()) when (k) {

                        "Keybind" -> {}

                        "Puzzle Overlay" -> to.add(k, v.deepCopy().also { if (!on && it.isJsonObject) it.asJsonObject.addProperty("enabled", false) })

                        "Style", "Player Names" -> to.add("Overlay $k", v)

                        else -> to.add(k, v)

                    }

                    modules.remove(o)

                }

                coreChanged = true

                changed = true

            }

            if (coreChanged) write(coreFile, core)

        }



        // Sound Tweaks -> Sounds settings, each on only if module was; Sounds turned on.

        module(modules, "Sound Tweaks")?.let { st ->

            val on = st.get("enabled")?.asBoolean != false

            val fresh = module(modules, "Sounds") == null

            val sounds = ensure("Sounds")

            if (on || fresh) sounds.addProperty("enabled", on)

            val to = settings(sounds)

            val from = settings(st)

            for (k in listOf("Mute Cooldown Sound", "Old Tuba Sound", "Old Ragnarock Sound"))

                to.addProperty(k, on && (from.get(k)?.asBoolean ?: true))

            modules.remove(st)

            changed = true

        }



        // Bonzo Sound -> Sounds setting; Sounds turned on.

        module(modules, "Bonzo Sound")?.let { b ->

            val on = b.get("enabled")?.asBoolean == true

            val fresh = module(modules, "Sounds") == null

            val sounds = ensure("Sounds")

            if (on || fresh) sounds.addProperty("enabled", on)

            val to = settings(sounds)

            to.addProperty("Bonzo Sound", on)

            for ((k, v) in settings(b).entrySet()) if (k != "Keybind") to.add("Bonzo $k", v)

            modules.remove(b)

            changed = true

        }



        // Arrow Fix, Arrow Swap Title, Arrow Hit Sound, ADM Quiver Display, Render Cleanup/Random Stuff arrow settings -> Arrows; each on only if its module was.

        run {

            if (module(modules, "Arrows") != null) return@run

            val core = if (Files.exists(coreFile)) JsonParser.parseString(Files.readString(coreFile)).asJsonArray else null

            val quiver = core?.let { module(it, "Quiver Display") }

            val fix = module(modules, "Arrow Fix")

            val swap = module(modules, "Arrow Swap Title")

            val hit = module(modules, "Arrow Hit Sound")

            val rc = module(modules, "Render Cleanup")

            val rs = module(modules, "Random Stuff")

            if (listOf(quiver, fix, swap, hit, rc, rs).all { it == null }) return@run

            fun on(m: JsonObject?, fallback: Boolean = false) = m?.get("enabled")?.asBoolean ?: fallback

            val to = settings(ensure("Arrows"))

            to.addProperty("No Shortbow Pullback", on(fix))

            to.addProperty("Quiver Display", on(quiver))

            quiver?.let(::settings)?.entrySet()?.forEach { (k, v) -> to.add(k, v) }

            if (swap != null) {

                val hud = settings(swap)["Arrow Swap Title"]?.takeIf { it.isJsonObject }?.asJsonObject?.deepCopy() ?: JsonObject()

                hud.addProperty("enabled", on(swap, true))

                to.add("Arrow Swap Title", hud)

            }

            to.addProperty("Arrow Hit Sound", on(hit))

            hit?.let(::settings)?.let { s -> for (k in listOf("Sound", "Sound Pitch", "Sound Volume")) s[k]?.let { to.add("Hit $k", it) } }

            for ((m, keys) in listOf(rc to listOf("Hide Grounded Arrows", "Hide Stuck Arrows"), rs to listOf("Hide Own Arrows Nearby"))) {

                val from = m?.let(::settings) ?: continue

                for (k in keys) from.remove(k)?.takeIf { it.isJsonPrimitive }?.let { to.addProperty(k, on(m) && it.asBoolean) }

            }

            listOfNotNull(fix, swap, hit).forEach(modules::remove)

            if (core != null && quiver != null) { core.remove(quiver); write(coreFile, core) }

            changed = true

        }



        // Screen Tweaks, Render Cleanup, Chat Tweaks, Tab Tweaks -> Visibility (on if any); switches of an off module go off -> nothing newly shown.

        run {

            val folded = VISIBILITY_SWITCHES.keys.mapNotNull { module(modules, it) }

            if (folded.isEmpty()) return@run

            fun on(m: JsonObject) = m["enabled"]?.asBoolean == true

            val existing = module(modules, "Visibility")

            val anyOn = existing?.let(::on) == true || folded.any(::on)

            val to = settings((existing ?: ensure("Visibility")).also { it.addProperty("enabled", anyOn) })

            for (m in folded) {

                val name = m["name"].asString

                for ((k, v) in settings(m).entrySet()) if ((k != "Keybind" || name == "Screen Tweaks") && !to.has(k)) to.add(k, v)

                if (anyOn && !on(m)) for (k in VISIBILITY_SWITCHES.getValue(name)) to.addProperty(k, false)

            }

            folded.forEach(modules::remove)

            changed = true

        }



        // Random Stuff Party Finder Classes -> Better Party Finder Show Missing List (ADM config); BPF off -> turned on w/o join messages.

        module(modules, "Random Stuff")?.let { rs ->

            val old = settings(rs).remove("Party Finder Classes") ?: return@let

            changed = true

            if (!Files.exists(coreFile)) return@let

            val on = (rs["enabled"]?.asBoolean ?: true) && old.isJsonPrimitive && old.asBoolean

            val core = JsonParser.parseString(Files.readString(coreFile)).asJsonArray

            val bpf = module(core, "Better Party Finder") ?: JsonObject().apply { addProperty("name", "Better Party Finder"); addProperty("enabled", false) }.also { core.add(it) }

            val s = settings(bpf)

            if (s.has("Show Missing List")) return@let

            s.addProperty("Show Missing List", on)

            if (on && bpf["enabled"]?.asBoolean != true) {

                bpf.addProperty("enabled", true)

                s.addProperty("Stats display", false)

                s.addProperty("Send Kick Line", false)

            }

            write(coreFile, core)

        }



        // Mob Highlight's Teammate Class Glow removed (ADM config).

        if (Files.exists(coreFile)) {

            val core = JsonParser.parseString(Files.readString(coreFile)).asJsonArray

            if (module(core, "Mob Highlight")?.let(::settings)?.remove("Teammate Class Glow") != null) write(coreFile, core)

        }



        // Phase Timers, Timers, ADM Tick Timers (Fire Freeze Hud + look) -> Tick Timers (on if any); timers of an off one go off; linked HUDs follow.

        run {

            val core = if (Files.exists(coreFile)) JsonParser.parseString(Files.readString(coreFile)).asJsonArray else null

            val phase = module(modules, "Phase Timers")

            val timers = module(modules, "Timers")

            val coreTicks = core?.let { module(it, "Tick Timers") }

            if (listOf(phase, timers, coreTicks).all { it == null } || module(modules, "Tick Timers") != null) return@run

            fun on(m: JsonObject?) = m?.get("enabled")?.asBoolean == true

            fun hudOff(s: JsonObject, key: String) = (s[key] as? JsonObject ?: JsonObject().also { s.add(key, it) }).addProperty("enabled", false)

            val anyOn = on(phase) || on(timers) || on(coreTicks)

            val to = settings(ensure("Tick Timers").also { it.addProperty("enabled", anyOn) })

            for (m in listOfNotNull(phase, timers)) for ((k, v) in settings(m).entrySet()) if (!to.has(k)) to.add(k, v)

            coreTicks?.let(::settings)?.let { s -> for (k in CORE_TICK_TIMERS_KEYS) s[k]?.let { to.add(k, it) } }

            if (anyOn) {

                if (!on(phase)) for (k in PHASE_TIMERS_SWITCHES) to.addProperty(k, false)

                if (!on(timers)) for (k in TIMERS_HUDS) hudOff(to, k)

                if (!on(coreTicks)) hudOff(to, "Fire Freeze Hud")

            }

            listOfNotNull(phase, timers).forEach(modules::remove)

            fun relink(list: JsonArray) = list.filterIsInstance<JsonObject>().flatMap { it.getAsJsonObject("settings")?.entrySet()?.map { e -> e.value }.orEmpty() }.filterIsInstance<JsonObject>().forEach { hud ->

                val link = hud["link"]?.takeIf { it.isJsonPrimitive }?.asString ?: return@forEach

                for (old in listOf("Phase Timers/", "Timers/")) if (link.startsWith(old)) hud.addProperty("link", "Tick Timers/" + link.removePrefix(old))

            }

            relink(modules)

            if (core != null) {

                coreTicks?.let(core::remove)

                relink(core)

                write(coreFile, core)

            }

            changed = true

        }



        // ADM terminal modules, Term Progress, Terminal Hitboxes -> Terminals sections, each on if its module was.

        run {

            if (module(modules, "Terminals") != null || module(modules, "Terminal GUIs") != null || module(modules, "Terminal Section") != null) return@run

            val core = if (Files.exists(coreFile)) JsonParser.parseString(Files.readString(coreFile)).asJsonArray else null

            val olds = TERMINAL_SECTIONS.mapNotNull { (name, switch, inCore) -> (if (inCore) core?.let { module(it, name) } else module(modules, name))?.let { Triple(it, switch, inCore) } }

            if (olds.isEmpty()) return@run

            val to = settings(ensure("Terminals"))

            for ((m, switch, _) in olds) {

                if (switch != null) to.addProperty(switch, m["enabled"]?.asBoolean ?: false)

                for ((k, v) in settings(m).entrySet()) {

                    if (k in TERMINAL_DROPPED) continue

                    when (k) {

                        "Render type" -> to.addProperty("Solver Style", if (v.isJsonPrimitive && v.asString == "CUSTOM_GUI") "CUSTOM" else "VANILLA")

                        "Stop Melody Solver" -> to.addProperty("Melody Solver", !(v.isJsonPrimitive && v.asBoolean))

                        else -> { val name = TERMINAL_RENAMES[k] ?: k; if (!to.has(name)) to.add(name, v) }

                    }

                }

            }

            fun relink(list: JsonArray) = list.filterIsInstance<JsonObject>().flatMap { it.getAsJsonObject("settings")?.entrySet()?.map { e -> e.value }.orEmpty() }.filterIsInstance<JsonObject>().forEach { hud ->

                val link = hud["link"]?.takeIf { it.isJsonPrimitive }?.asString ?: return@forEach

                for ((old, _, _) in TERMINAL_SECTIONS) if (link.startsWith("$old/")) hud.addProperty("link", "Terminals/" + link.removePrefix("$old/"))

            }

            for ((m, _, inCore) in olds) if (!inCore) modules.remove(m)

            relink(modules)

            if (core != null) {

                for ((m, _, inCore) in olds) if (inCore) core.remove(m)

                relink(core)

                write(coreFile, core)

            }

            changed = true

        }



        // Dungeon/Boss/Temporary Waypoints -> Waypoints (on if any); Party Waypoints -> Temporary Waypoints' From Party Chat.

        run {

            val core = if (Files.exists(coreFile)) JsonParser.parseString(Files.readString(coreFile)).asJsonArray else JsonArray()

            val dw = module(core, "Dungeon Waypoints")

            val tw = module(core, "Temporary Waypoints")

            val bw = module(modules, "Boss Waypoints")

            if (listOf(dw, tw, bw).all { it == null } || module(core, "Waypoints") != null) return@run

            fun on(m: JsonObject?) = m?.get("enabled")?.asBoolean == true

            val w = dw ?: JsonObject().apply { addProperty("name", "Waypoints"); add("settings", JsonObject()) }.also { core.add(it) }

            w.addProperty("name", "Waypoints")

            w.addProperty("enabled", on(dw) || on(bw) || on(tw))

            tw?.let { settings(w).addProperty("Party Waypoints", on(it) && (settings(it)["From Party Chat"]?.asBoolean ?: true)) }

            tw?.let(core::remove)

            write(coreFile, core)

            bw?.let { modules.remove(it); changed = true }

        }



        // SS Practice -> Devices' SS Practice section, on if it was (Size -> Practice Size).

        module(modules, "SS Practice")?.let { ssp ->

            val to = settings(ensure("Devices"))

            if (!to.has("Enable SS Practice")) to.addProperty("Enable SS Practice", ssp["enabled"]?.asBoolean ?: true)

            for ((k, v) in settings(ssp).entrySet()) { val key = if (k == "Size") "Practice Size" else k; if (!to.has(key)) to.add(key, v) }

            modules.remove(ssp)

            changed = true

        }



        // ADM Simon Says, Arrow Align, Arrows Device -> Devices sections, each on if module was.

        run {

            if (settings(module(modules, "Devices") ?: JsonObject()).has("Enable Simon Says") || !Files.exists(coreFile)) return@run

            val core = JsonParser.parseString(Files.readString(coreFile)).asJsonArray

            val olds = DEVICE_SECTIONS.mapNotNull { (name, switch) -> module(core, name)?.let { Triple(it, name, switch) } }

            if (olds.isEmpty()) return@run

            val to = settings(ensure("Devices"))

            for ((m, name, switch) in olds) {

                to.addProperty(switch, m["enabled"]?.asBoolean ?: false)

                for ((k, v) in settings(m).entrySet()) {

                    if (k in DEVICE_DROPPED) continue

                    val key = DEVICE_RENAMES["$name/$k"] ?: k

                    if (!to.has(key)) to.add(key, v)

                }

                core.remove(m)

            }

            write(coreFile, core)

            changed = true

        }



        // Secret Clicked, Item Highlight, Close Chest On Key, Waypoints' Secret Waypoints -> Secrets (on if any); each switch = was on.

        run {

            if (!Files.exists(coreFile)) return@run

            val core = JsonParser.parseString(Files.readString(coreFile)).asJsonArray

            if (module(core, "Secrets") != null) return@run

            fun on(m: JsonObject?) = m?.get("enabled")?.asBoolean == true

            val sc = module(core, "Secret Clicked")

            val ih = module(modules, "Item Highlight")

            val cc = module(modules, "Close Chest On Key")

            val wp = module(core, "Waypoints")

            val sw = wp?.let(::settings)?.let { w -> SECRET_WAYPOINT_KEYS.filter(w::has).associateWith { w.remove(it) } }.orEmpty()

            if (sc == null && ih == null && cc == null && sw.isEmpty()) return@run

            val swOn = on(wp) && sw["Secret Waypoints"]?.let { it.isJsonPrimitive && it.asBoolean } == true

            val anyOn = on(sc) || on(ih) || on(cc) || swOn

            val secrets = sc ?: JsonObject().apply { add("settings", JsonObject()) }.also { core.add(it) }

            secrets.addProperty("name", "Secrets")

            secrets.addProperty("enabled", anyOn)

            val to = settings(secrets)

            to.remove("Secret Boxes Dropdown")

            to.remove("Secret Chime Dropdown")

            if (anyOn && !on(sc)) { to.addProperty("Secret Boxes", false); to.addProperty("Secret Chime", false) }

            for ((k, v) in sw) if (k != "Secret Waypoint Settings" && !to.has(k)) to.add(k, v)

            if (anyOn && !swOn && sw.isNotEmpty()) to.addProperty("Secret Waypoints", false)

            to.addProperty("Item Highlight", on(ih))

            ih?.let(::settings)?.let { s -> for (k in ITEM_HIGHLIGHT_KEYS) s[k]?.let { if (!to.has(k)) to.add(k, it) } }

            to.addProperty("Close Chest On Key", on(cc))

            write(coreFile, core)

            listOfNotNull(ih, cc).forEach { modules.remove(it); changed = true }

        }



        // Mob Highlight -> Highlights.

        if (Files.exists(coreFile)) {

            val core = JsonParser.parseString(Files.readString(coreFile)).asJsonArray

            val old = module(core, "Mob Highlight")

            if (old != null && module(core, "Highlights") == null) { old.addProperty("name", "Highlights"); write(coreFile, core) }

        }



        // ADM Map Info, Extra Stats, Score Time, Room Alerts, Clear Breakdown -> Clear Info sections, each on if module was.
        // Map Info's Full Hud -> Map Info HUD; the two sounds + Score Time's Alert get section-name prefix.

        run {

            if (module(modules, "Clear Info") != null) return@run

            val core = if (Files.exists(coreFile)) JsonParser.parseString(Files.readString(coreFile)).asJsonArray else JsonArray()

            val mi = module(core, "Map Info")

            val es = module(core, "Extra Stats")

            val st = module(modules, "Score Time")

            val ra = module(modules, "Room Alerts")

            val cb = module(modules, "Clear Breakdown")

            if (listOf(mi, es, st, ra, cb).all { it == null }) return@run

            fun on(m: JsonObject?) = m?.get("enabled")?.asBoolean == true

            val to = settings(ensure("Clear Info"))

            fun copy(m: JsonObject?, keys: Map<String, String>) {

                val from = m?.let(::settings) ?: return

                for ((k, key) in keys) from[k]?.let { if (!to.has(key)) to.add(key, it) }

            }

            fun sound(prefix: String) = listOf("Sound", "Sound Id", "Sound Pitch", "Sound Volume").associateWith { prefix + it }

            to.addProperty("Enable Map Info", on(mi))

            copy(mi, mapOf("Full Hud" to "Map Info HUD", "Disable in boss" to "Disable in boss", "300 Score Alert" to "300 Score Alert",

                "Highlight Portal" to "Highlight Portal", "Paul Score" to "Paul Score"))

            to.addProperty("Enable Score Time", on(st))

            copy(st, mapOf("S Score" to "S Score", "Min Secrets" to "Min Secrets", "Alert" to "Score Time Title") + sound("Score Time "))

            to.addProperty("Enable Room Alerts", on(ra))

            copy(ra, listOf("Cleared", "Secrets Done", "Display Time", "Key Rooms", "No Blood Room").associateWith { it } + sound("Room Alert "))

            to.addProperty("Enable Extra Stats", on(es))

            copy(es, listOf("Show Bits", "Show Class EXP", "Show Combat Stats", "Show Team Stats", "Show Teammates").associateWith { it })

            to.addProperty("Enable Clear Breakdown", on(cb))

            module(modules, "Clear Info")?.addProperty("enabled", listOf(mi, es, st, ra, cb).any(::on))

            listOfNotNull(st, ra, cb).forEach { modules.remove(it) }

            if (mi != null || es != null) { listOfNotNull(mi, es).forEach { core.remove(it) }; write(coreFile, core) }

            changed = true

        }



        // Health & Mana -> section of ADM Player Display; bars/hiding stay off where module was off.

        module(modules, "Health & Mana")?.let { hm ->

            if (!Files.exists(coreFile)) return@let

            val on = hm["enabled"]?.asBoolean == true

            val core = JsonParser.parseString(Files.readString(coreFile)).asJsonArray

            val pd = module(core, "Player Display") ?: JsonObject().apply { addProperty("name", "Player Display"); addProperty("enabled", on) }.also { core.add(it) }

            val to = settings(pd)

            for ((k, v) in settings(hm).entrySet()) {

                if (k == "Keybind" || to.has(k)) continue

                val copy = v.deepCopy()

                if (!on && copy.isJsonObject) copy.asJsonObject.addProperty("enabled", false)

                if (!on && k == "Hide Health/Mana Above %") to.addProperty(k, false) else to.add(k, copy)

            }

            if (on && pd["enabled"]?.asBoolean != true) pd.addProperty("enabled", true)

            write(coreFile, core)

            modules.remove(hm)

            changed = true

        }



        // Random Stuff visibility settings -> Visibility, terminal numbers -> Terminals. RS off -> its switches off; off target turns on only for a switch that was on, own switches off.

        module(modules, "Random Stuff")?.let { rs ->

            val from = settings(rs)

            val rsOn = rs["enabled"]?.asBoolean == true

            fun move(name: String, switches: List<String>, others: List<String>, ownSwitches: List<String>, defaultOn: Boolean) {

                if ((switches + others).none(from::has)) return

                val existing = module(modules, name)

                val wasOn = existing?.get("enabled")?.asBoolean ?: defaultOn

                val target = existing ?: JsonObject().apply { addProperty("name", name); addProperty("enabled", wasOn); add("settings", JsonObject()) }.also { modules.add(it) }

                val to = settings(target)

                var anyOn = false

                for (k in switches) {

                    val v = from.remove(k) ?: continue

                    val on = rsOn && v.isJsonPrimitive && v.asJsonPrimitive.isBoolean && v.asBoolean

                    anyOn = anyOn || on

                    if (!to.has(k)) to.add(k, if (rsOn) v else com.google.gson.JsonPrimitive(false))

                }

                for (k in others) from.remove(k)?.let { if (!to.has(k)) to.add(k, it) }

                if (anyOn && !wasOn) {

                    target.addProperty("enabled", true)

                    for (k in ownSwitches) to.addProperty(k, false)

                }

                changed = true

            }

            move("Visibility", RS_VISIBILITY_SWITCHES, RS_VISIBILITY_OTHERS, VISIBILITY_SWITCHES.values.flatten(), false)

            move(if (module(modules, "Terminal GUIs") != null) "Terminal GUIs" else "Terminals", listOf("Hide Numbers' Numbers"), listOf("Show Next Numbers"), TERMINAL_SECTIONS.mapNotNull { it.second }, true)

        }



        // LCM Melee Warning -> Mage Beam setting; Mage Beam turned on.

        module(modules, "LCM Melee Warning")?.let { lcm ->

            if (!Files.exists(coreFile)) return@let

            val on = lcm["enabled"]?.asBoolean == true

            val core = JsonParser.parseString(Files.readString(coreFile)).asJsonArray

            val beam = module(core, "Mage Beam") ?: JsonObject().apply { addProperty("name", "Mage Beam"); addProperty("enabled", false) }.also { core.add(it) }

            val to = settings(beam)

            to.addProperty("LCM Melee Warning", on)

            settings(lcm)["Play Sound"]?.let { to.add("Melee Warning Sound", it) }

            settings(lcm)["Repeat Every"]?.let { to.add("Melee Warning Repeat", it) }

            if (on && beam["enabled"]?.asBoolean != true) beam.addProperty("enabled", true)

            write(coreFile, core)

            modules.remove(lcm)

            changed = true

        }



        // Scoreboard and Nametags -> Visibility sections; switches stay off where it was off.

        module(modules, "Scoreboard and Nametags")?.let { sn ->

            val on = sn["enabled"]?.asBoolean == true

            val vis = ensure("Visibility")

            val to = settings(vis)

            for ((k, v) in settings(sn).entrySet()) {

                if (k == "Keybind" || k == "Scoreboard" || k == "Names" || k == "Server ID" || k == "Nametags") continue

                val copy = v.deepCopy()

                if (!on && copy.isJsonObject) copy.asJsonObject.addProperty("enabled", false)

                if (!on && copy.isJsonPrimitive && copy.asJsonPrimitive.isBoolean && k != "Hide Address") to.addProperty(k, false) else to.add(k, copy)

            }

            if (on && vis["enabled"]?.asBoolean != true) vis.addProperty("enabled", true)

            modules.remove(sn)

            changed = true

        }



        // Hide Portal Overlay -> Visibility.

        if (Files.exists(coreFile)) run {

            val core = JsonParser.parseString(Files.readString(coreFile)).asJsonArray

            val cam = module(core, "Camera") ?: return@run

            val s = settings(cam)

            val v = s["Hide Portal Overlay"] ?: return@run

            settings(ensure("Visibility")).addProperty("Hide Portal Overlay", cam["enabled"]?.asBoolean == true && v.asBoolean)

            s.remove("Hide Portal Overlay")

            write(coreFile, core)

            changed = true

        }



        // Puzzles' Draft prompt -> Draft (Prompt|Auto).

        if (Files.exists(coreFile)) run {

            val core = JsonParser.parseString(Files.readString(coreFile)).asJsonArray

            val s = module(core, "Puzzles")?.let(::settings) ?: return@run

            val v = s.remove("Draft prompt") ?: return@run

            if (!s.has("Draft")) s.add("Draft", v)

            write(coreFile, core)

        }



        // LCM Style now uses Dungeon Map colours; where it was on, its colours carry over.

        if (Files.exists(coreFile)) run {

            val core = JsonParser.parseString(Files.readString(coreFile)).asJsonArray

            val s = module(core, "Dungeon Map")?.let(::settings) ?: return@run

            if (!s.has("LCM Normal Room")) return@run

            val lcmOn = s["LCM Style"]?.asBoolean == true

            val pairs = listOf("LCM Unopened Room" to "Unknown Room", "LCM Normal Room" to "Normal Room", "LCM Puzzle Room" to "Puzzle Room",

                "LCM Trap Room" to "Trap Room", "LCM Yellow Room" to "Champion Room", "LCM Blood Room" to "Blood Room", "LCM Entrance Room" to "Entrance Room",

                "LCM Fairy Room" to "Fairy Room", "LCM Rare Room" to "Rare Room", "LCM Background" to "Background Color", "LCM Border" to "Background Outline",

                "LCM Border Width" to "Outline Width", "LCM Own Marker" to "Own Marker Color")

            for ((from, to) in pairs) {

                val v = s.remove(from) ?: continue

                if (lcmOn || to == "Rare Room" || to == "Outline Width" || to == "Own Marker Color") s.add(to, v)

            }

            write(coreFile, core)

        }



        // Etherwarp's Legit Zpew setting (ADM config) -> own module again; on where both were.

        if (Files.exists(coreFile)) run {

            val core = JsonParser.parseString(Files.readString(coreFile)).asJsonArray

            val ew = module(core, "Etherwarp") ?: return@run

            val old = settings(ew)

            val on = old.remove("Legit Zpew") ?: return@run

            val moved = JsonObject()

            for (key in ZPEW_KEYS) old.remove(key)?.let { moved.add(key, it) }

            if (module(modules, "Legit Zpew") == null) modules.add(JsonObject().apply {

                addProperty("name", "Legit Zpew")

                addProperty("enabled", on.asBoolean && ew["enabled"]?.asBoolean == true)

                add("settings", moved)

            })

            write(file, modules)

            write(coreFile, core)

        }

        // Legit Zpew In Ice Fill -> In Puzzles.

        module(modules, "Legit Zpew")?.let(::settings)?.let { s ->

            val v = s.remove("In Ice Fill") ?: return@let

            if (!s.has("In Puzzles")) s.add("In Puzzles", v)

            changed = true

        }

        // Secret waypoint colours still on old defaults -> ADM's.
        if (Files.exists(coreFile)) run {
            val core = JsonParser.parseString(Files.readString(coreFile)).asJsonArray
            val s = module(core, "Secrets")?.let(::settings) ?: return@run
            var moved = false
            for ((key, old, new) in listOf(Triple("Chest Color", "#FFAA00FF", "#00FF00FF"), Triple("Item Color", "#5555FFFF", "#0000FFFF"),
                    Triple("Essence Color", "#AA00AAFF", "#FF00FFFF"), Triple("Bat Color", "#55FF55FF", "#00FF96FF"), Triple("Redstone Key Color", "#FF5555FF", "#FF0000FF"))) {
                if (s[key]?.takeIf { it.isJsonPrimitive }?.asString.equals(old, true)) { s.addProperty(key, new); moved = true }
            }
            if (moved) write(coreFile, core)
        }

        if (Files.exists(coreFile)) {
            val core = JsonParser.parseString(Files.readString(coreFile)).asJsonArray
            if (renameValues(core)) write(coreFile, core)
            val sprint = module(core, "Auto Sprint")
            val rs = module(modules, "Random Stuff")
            if (sprint != null && rs != null && !settings(rs).has("Auto Sprint")) { settings(rs).addProperty("Auto Sprint", sprint["enabled"]?.asBoolean == true); changed = true }
            val cursor = module(core, "No Cursor Reset")
            if (cursor != null && rs != null && !settings(rs).has("No Cursor Reset")) {
                settings(rs).addProperty("No Cursor Reset", cursor["enabled"]?.asBoolean == true)
                settings(cursor)["Unhook Timeout"]?.let { settings(rs).add("Unhook Timeout", it) }
                changed = true
            }
            val old = module(core, "Menu Keybinds")
            if (old != null && module(core, "LD WD Pet Keybinds") == null) { old.addProperty("name", "LD WD Pet Keybinds"); write(coreFile, core) }
        }

        // Terminals split -> "Terminal GUIs" + "Terminal Section" (2026-12-03).
        run {
            val old = module(modules, "Terminals") ?: return@run
            val oldEnabled = old["enabled"]?.asBoolean ?: true
            val oldSettings = settings(old)
            val guis = module(modules, "Terminal GUIs") ?: JsonObject().apply {
                addProperty("name", "Terminal GUIs"); addProperty("enabled", oldEnabled); add("settings", JsonObject())
            }.also { modules.add(it) }
            val section = module(modules, "Terminal Section") ?: JsonObject().apply {
                addProperty("name", "Terminal Section"); addProperty("enabled", oldEnabled); add("settings", JsonObject())
            }.also { modules.add(it) }
            val guisSettings = settings(guis)
            val sectionSettings = settings(section)
            for ((k, v) in oldSettings.entrySet()) {
                val isSection = k in TERMINAL_SECTION_SPLIT_KEYS ||
                    k.startsWith("Gate Sound") || k.startsWith("Done Sound") || k.startsWith("Last Sound") ||
                    k == "Play Gate Sound" || k == "Play Done Sound" || k == "Play Last Sound"
                val target = if (isSection) sectionSettings else guisSettings
                if (!target.has(k)) target.add(k, v.deepCopy())
            }
            fun relinkSplit(list: JsonArray): Boolean {
                var relinked = false
                list.filterIsInstance<JsonObject>()
                    .flatMap { it.getAsJsonObject("settings")?.entrySet()?.map { e -> e.value }.orEmpty() }
                    .filterIsInstance<JsonObject>()
                    .forEach { hud ->
                        val link = hud["link"]?.takeIf { it.isJsonPrimitive }?.asString ?: return@forEach
                        if (link.startsWith("Terminals/")) {
                            hud.addProperty("link", "Terminal Section/" + link.removePrefix("Terminals/"))
                            relinked = true
                        }
                    }
                return relinked
            }
            modules.remove(old)
            relinkSplit(modules)
            if (Files.exists(coreFile)) {
                val core = JsonParser.parseString(Files.readString(coreFile)).asJsonArray
                if (relinkSplit(core)) write(coreFile, core)
            }
            changed = true
        }

        // Wither Dragons / Storm Last Breath: Terminator vs Last Breath settings named apart; Party Arrow Hits -> Dragon Damage Leaderboard (2026-12-09)
        if (Files.exists(coreFile)) {
            val core = JsonParser.parseString(Files.readString(coreFile)).asJsonArray
            var moved = false
            fun renameIn(name: String, pairs: List<Pair<String, String>>) {
                val s = module(core, name)?.let { settings(it) } ?: return
                for ((o, n) in pairs) s.remove(o)?.let { if (!s.has(n)) s.add(n, it); moved = true }
            }
            renameIn("Wither Dragons", listOf("Aim Target" to "Terminator Aim Target", "Target Color" to "Terminator Aim Color", "Arrow Hits" to "My Arrow Hits",
                "Release Ding" to "Last Breath Ding", "Aim Marker" to "Last Breath Aim Marker", "Marker Color" to "Last Breath Marker Color", "Last Breath HUD" to "Last Breath Status",
                "Party Arrow Hits" to "Dragon Damage Leaderboard"))
            renameIn("Storm Last Breath", listOf("Release Ding" to "Purple Release Ding", "Aim Marker" to "Purple Aim Marker", "Marker Color" to "Purple Marker Color"))
            if (moved) write(coreFile, core)
        }

        // "Wall Nametags" defaulted to Hide, saved as INSTANT (now HIDE). ADM saves every value, so a saved INSTANT can't be told
        // from a choice: everyone on it moves to Vanilla once. INSTANT is never written again.
        module(modules, "Render Engine")?.let { settings(it) }?.let { s ->
            if (s["Wall Nametags"]?.takeIf { it.isJsonPrimitive }?.asString == "INSTANT") {
                s.addProperty("Wall Nametags", "DEFAULT")
                changed = true
            }
        }
        // "Behind-Wall Mobs" (on by default) became the opt-in "Behind-Wall Mob Rays".
        module(modules, "Entity Culling")?.let { settings(it) }?.let { s ->
            if (s.remove("Behind-Wall Mobs") != null) changed = true
        }

        if (renameValues(modules)) changed = true

        if (changed) {

            Files.createDirectories(file.parent)

            write(file, modules)

        }

        return changed

    }



    private val ZPEW_KEYS = listOf(

        "Etherwarp", "0 Ping Etherwarp Sound", "AOTE / AOTV", "0 Ping AOTV Sound", "Hyperion", "0 Ping Hyperion Sound",

        "In Puzzles", "In Ice Fill", "Debug Log", "Capture Misses", "Capture Hits",

    )



    private val SECRET_WAYPOINT_KEYS = listOf(

        "Secret Waypoint Settings", "Secret Waypoints", "Chest Color", "Item Color", "Essence Color", "Bat Color", "Redstone Key Color",

        "Lever Color", "Secret Text", "Hide Collected", "Secret Through Walls",

    )



    private val ITEM_HIGHLIGHT_KEYS = listOf("Far Color", "Fresh Color", "Ready Color")



    private val DEVICE_SECTIONS = listOf("Simon Says" to "Enable Simon Says", "Arrow Align" to "Enable Arrow Align", "Arrows Device" to "Enable Arrows Device")



    private val DEVICE_RENAMES = mapOf(

        "Simon Says/Style" to "Box Style", "Simon Says/Party Message" to "Break Party Message", "Simon Says/Title" to "Break Title",

        "Simon Says/Sound" to "Break Sound", "Arrow Align/Block Wrong Clicks" to "Align Block Wrong Clicks",

        "Arrows Device/Depth check" to "Depth Check", "Arrows Device/Device complete alert" to "Device Complete Alert",

    )



    private val DEVICE_DROPPED = setOf("Custom Sounds Dropdown", "Reset")



    // (old module, its Terminals switch or null=always on, lived in ADM config)
    private val TERMINAL_SECTIONS = listOf<Triple<String, String?, Boolean>>(

        Triple("Terminal Solver", "Enable Solver", true), Triple("Terminal Times", "Enable Times", true),

        Triple("Term Progress", "Enable Progress", false), Triple("Terminal Sounds", "Enable Sounds", true),

        Triple("Terminals Status", "Enable Status", true), Triple("Terminal Titles", "Enable Titles", true),

        Triple("Terminal Hitboxes", "Enable Hitboxes", false), Triple("Terminal Simulator", null, true),

    )



    private val TERMINAL_RENAMES = mapOf(

        "Normal Term Size" to "Vanilla Scale", "Term Size" to "Custom Size", "Slot gap" to "Slot Gap",

        "Terminal Times" to "Chat Times", "Terminal Splits" to "Section Splits", "Use Real Time" to "Real Time",

        "Show" to "Waypoints For", "Style" to "Waypoint Style", "Waypoint color" to "Waypoint Color",

        "Through Walls" to "Waypoints Through Walls", "Hide Default" to "Hide Default Names", "Ping" to "Simulator Ping",

    )



    private val TERMINAL_SECTION_SPLIT_KEYS = setOf(
        "Times", "Enable Times", "Chat Times", "Section Splits", "Real Time", "Two Decimals", "Reset PBs", "TerminalPBs",
        "Progress", "Enable Progress", "Terminal Labels", "Label Size", "Chat Melody", "Countdown", "Terminal Progress", "Simon Says Progress",
        "Status", "Enable Status", "Term Info", "Current Section", "Section Progress", "Color Progress", "Waypoints", "Waypoints For", "Waypoint Style", "Waypoint Color", "Waypoints Through Walls", "Terminal Numbers", "Hide Default Names",
        "Gate Warning", "Enable Gate Warning", "Tasks Left", "Warning Duration", "Gate Warning HUD", "Gate Warning Sound",
        "Done Warning", "Enable Done Warning", "Section 1", "Section 2", "Section 3", "Section 4", "Done Warning Duration", "Done Warning HUD", "Done Warning Sound",
        "Last Warning", "Enable Last Warning", "Last Warning Duration", "Last Warning HUD", "Last Warning Sound",
        "Titles", "Enable Titles", "Self Only", "Hide Others", "Hide At Pre4", "Hide At SS", "Title Duration", "Use Subtitle", "Replace Terminal", "Replace Lever", "Replace Device", "Replace Gate", "Phase Done", "Progress Color", "Custom Title",
        "Hitboxes", "Enable Hitboxes", "Section Aiming", "Section In Range", "Section Out Of Range", "Other Section Aiming", "Other Section In Range", "Other Section Out Of Range", "Terminal Fill", "Terminals Through Walls", "Hitbox Numbers", "Hitbox Number Size", "Tracer", "Tracer Role Set", "Tracer Class", "Tracer Color",
    )

    private val TERMINAL_DROPPED = setOf(

        "Solver Functionality", "Client Prediction", "Resolve timeout", "Click Prot Dropdown", "First Click Prot", "Server Lag",

        "Lag Protection Ticks", "Color Settings", "Debug", "Adopted Term Info Settings", "Look", "Simple Mode",

    )



    // "Core Style" -> "Style"; Core Leap Highlight keeps name.
    private fun recoreKey(key: String) = if (key == "Core Leap Highlight" || !key.startsWith("Core ")) key else key.removePrefix("Core ")



    private val RANDOM_STUFF_RENAMES = mapOf("Hide Scoreboard Lines" to "Clean Scoreboard", "Skip Loading Screen" to "Clean Loading Screen", "Hide Numbers in Numbers" to "Hide Numbers' Numbers")



    private val STORM_HITBOX_KEYS = listOf("Hitbox Seconds", "Hitbox Margins", "Pillar Outline", "Inside Color", "Outside Color")





    private val VISIBILITY_SWITCHES = mapOf(

        "Screen Tweaks" to listOf(

            "No Vignette", "No Water Overlay", "No Suffocation Overlay", "Hide Potion Effect HUD", "Hide Inventory Effects", "No Fog",

            "Fullbright", "No Text Shadow", "No Glass Pane Highlight", "Hide Offhand Slot Background", "Sidebar Colors", "Dark Mode", "Time Changer",

        ),

        "Render Cleanup" to listOf(

            "Hide Block Break Particles", "Hide Smoke Particles", "Hide Explosion Particles", "Hide Entity Fire", "Hide Fire Overlay",

            "Disable Glowing", "Hide Falling Blocks", "Hide Lightning", "Hide Experience Orbs", "Hide Death Animation", "Hide Dying Armor Stands",

            "Hide Archer Passive", "Hide Healer Fairy", "Hide Soul Weaver", "Hide Tentacle Head", "Hide Players",

        ),

        "Chat Tweaks" to listOf("Remove Chat Limit", "Compact Chat", "Hide Empty Messages", "Compact Hoppity Messages", "Copy On Right Click"),

        "Tab Tweaks" to listOf("Remove Tab Ping", "Remove Useless Tab Heads"),

    )



    private val RS_VISIBILITY_SWITCHES = listOf(

        "Hide Dungeon Sheep", "Hide Item Names", "Hide Recipe Book", "Hide Action Bar", "Black Sky", "Blur In GUI", "No Enchant Glint",

        "No Drop Animation", "Clean Menus", "Clean Loading Screen", "Clean Scoreboard", "Clean Chat",

    )



    private val RS_VISIBILITY_OTHERS = listOf(

        "Blur Strength", "Scoreboard: Hide Catacombs Location", "Scoreboard: Hide Time Elapsed", "Scoreboard: Hide Cleared %", "Log Hidden Lines",

    )



    private val PHASE_TIMERS_SWITCHES = listOf("Maxor Tick Timer", "Storm Timer", "Term Start Timer", "Goldor Timer")



    private val TIMERS_HUDS = listOf(

        "Clear Countdown", "Portal Text", "Exit Core Text", "Maxor Move", "Crystal Spawn", "Purple Pad", "Giga Lightning", "Storm Death Time",

        "Section Time", "Necron DPS", "Tac Insertion",

    )



    private val CORE_TICK_TIMERS_KEYS = listOf("Fire Freeze Hud", "Display in Ticks", "Display Symbol", "Show Prefix")



    private val TIMERS_KEYS = mapOf("Boss Enter Timer" to "Clear Countdown", "Portal Text" to "Portal Text", "Portal Chime" to "Portal Chime")



    private val HEALTH_MANA_KEYS = listOf(

        "Hide Health/Mana Above %", "Threshold", "Health Bar HUD", "Health Bar Width", "Health Bar Height",

        "Mana Bar HUD", "Mana Bar Width", "Mana Bar Height",

    )



    private val POV_SHOW_IN = mapOf(

        "ONLY_IN_BLOOD_RUSH" to "Only In Blood Rush", "ONLY_IN_BOSS" to "Only In Boss", "ONLY_IN_GOLDOR" to "Only In Goldor",

    )



    // temp file + atomic move: crash mid-write can't truncate settings.

    private fun write(file: Path, json: JsonArray) {

        val tmp = file.resolveSibling(file.fileName.toString() + ".tmp")

        Files.writeString(tmp, GsonBuilder().setPrettyPrinting().create().toJson(json))

        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)

    }



    private fun module(list: JsonArray, name: String): JsonObject? =

        list.firstOrNull { it.isJsonObject && it.asJsonObject["name"]?.asString == name }?.asJsonObject



    private fun settings(m: JsonObject): JsonObject =

        m.getAsJsonObject("settings") ?: JsonObject().also { m.add("settings", it) }

}

