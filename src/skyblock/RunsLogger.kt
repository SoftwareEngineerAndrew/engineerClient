package com.engineerclient.skyblock

import com.adm.events.*
import com.adm.events.core.*
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.engineerclient.EngineerClient
import com.engineerclient.misc.DiskWrites
import com.google.gson.*
import com.google.gson.reflect.TypeToken
import com.mojang.brigadier.arguments.StringArgumentType
import com.mojang.brigadier.context.CommandContext
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback
import net.fabricmc.fabric.api.client.command.v2.ClientCommands.*
import java.nio.file.*
import java.time.LocalDate
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.GZIPInputStream

private val RUN_SCORE = Regex("""^\s*Team Score: (\d+) \((.{1,2})\)""")
private val RUN_DEFEATED = Regex("""^\s*☠ Defeated .+ in (?:(\d+)h )?(?:(\d+)m )?(\d+)s( \(NEW RECORD!\))?$""")

object AdrDayRuns {
    private val dir get() = EngineerClient.mc.gameDirectory.toPath().resolve("config").resolve("engineerclient").resolve("adr").resolve("runs")
    private val SECRETS = Regex("""^\s*Secrets Found: (\d+)"""); private val DIED = Regex("""^ ☠ .+ (?:died|was killed)""")
    private val cache = ConcurrentHashMap<String, Pair<Long, RunsLogger.Run?>>()

    fun today(): List<RunsLogger.Run> {
        if (!Files.isDirectory(dir)) return emptyList(); val day = LocalDate.now().toString()
        val files = Files.list(dir).use { s -> s.filter { val n = it.fileName.toString(); n.startsWith(day) && n.endsWith(".jsonl.gz") }.sorted().toList() }
        return files.mapNotNull { f ->
            val size = Files.size(f); val name = f.fileName.toString(); val c = cache[name]
            if (c != null && c.first == size) c.second else read(f, day).also { cache[name] = size to it }
        }
    }

    private fun read(file: Path, day: String): RunsLogger.Run? = runCatching {
        val floor = file.fileName.toString().removeSuffix(".jsonl.gz").substringAfterLast('_')
        var start = 0L; var score = -1; var rank = ""; var seconds = 0; var pb = false; var secrets = 0; var deaths = 0; var party = emptyList<String>()
        GZIPInputStream(Files.newInputStream(file)).bufferedReader().useLines { lines ->
            for (line in lines) when {
                line.startsWith("{\"k\":\"chat\"") -> {
                    val m = JsonParser.parseString(line).asJsonObject["m"]?.asString ?: continue
                    RUN_SCORE.find(m)?.let { if (score < 0) { score = it.groupValues[1].toInt(); rank = it.groupValues[2] } }
                    RUN_DEFEATED.find(m)?.let { r -> seconds = (r.groupValues[1].toIntOrNull() ?: 0) * 3600 + (r.groupValues[2].toIntOrNull() ?: 0) * 60 + r.groupValues[3].toInt(); pb = r.groupValues[4].isNotEmpty() }
                    SECRETS.find(m)?.let { secrets = it.groupValues[1].toInt() }
                    if (score < 0 && DIED.containsMatchIn(m)) deaths++
                }
                line.startsWith("{\"k\":\"party\"") -> {
                    val names = JsonParser.parseString(line).asJsonObject.getAsJsonArray("m")?.mapNotNull { it.asJsonArray.firstOrNull()?.asString }.orEmpty()
                    if (names.size >= party.size) party = names
                }
                line.startsWith("{\"k\":\"meta\"") -> start = JsonParser.parseString(line).asJsonObject["startMs"]?.asLong ?: 0L
            }
        }
        if (score < 0) null else RunsLogger.Run(day, start, floor, seconds, score, rank, deaths, secrets, pb, party)
    }.getOrElse { EngineerClient.logger.warn("[ec] runslog: couldn't read ${file.fileName}", it); null }
}

object RunsLogger {
    data class Run(
        val date: String = "", val at: Long = 0, val floor: String = "", val seconds: Int = 0, val score: Int = 0,
        val rank: String = "", val deaths: Int = 0, val secrets: Int = 0, val pb: Boolean = false,
        val party: List<String> = emptyList(), val classes: List<String>? = null, val milestone: Int = 0,
    )

    private val file get() = EngineerClient.mc.gameDirectory.toPath().resolve("config").resolve("engineerclient").resolve("runs-log.json")
    private val gson = GsonBuilder().create(); private val runs: MutableList<Run> by lazy { load() }
    private val colorCode = Regex("§."); private val milestoneRegex = Regex("^\\w+ Milestone ([❶❷❸❹❺❻❼❽❾]):")
    private var pending: Run? = null; private var milestone = 0

    fun install() {
        on<MessageEvent.Chat> {
            if (!DungeonUtils.inDungeons) return@on; val text = message.replace(colorCode, "")
            milestoneRegex.find(text)?.let { milestone = it.groupValues[1][0] - '❶' + 1; return@on }
            RUN_SCORE.find(text)?.let { m ->
                if (pending != null) return@on; val mates = DungeonUtils.dungeonTeammates
                pending = Run(LocalDate.now().toString(), System.currentTimeMillis(), DungeonUtils.floor?.name ?: "?", 0,
                    m.groupValues[1].toInt(), m.groupValues[2], DungeonUtils.deathCount, DungeonUtils.secretCount, false,
                    mates.map { it.name }, mates.map { it.clazz.name }, milestone); return@on
            }
            RUN_DEFEATED.find(text)?.let { m ->
                val run = pending ?: return@on
                val sec = (m.groupValues[1].toIntOrNull() ?: 0) * 3600 + (m.groupValues[2].toIntOrNull() ?: 0) * 60 + m.groupValues[3].toInt()
                save(run.copy(seconds = sec, pb = m.groupValues[4].isNotEmpty()))
            }
        }
        on<LevelEvent.Unload> { flush() }
        ClientCommandRegistrationCallback.EVENT.register { d, _ ->
            d.register(literal("runslog")
                .executes { show(DungeonUtils.floor?.name ?: runs.lastOrNull()?.floor ?: "F7", false); 1 }
                .then(literal("today").executes { show(DungeonUtils.floor?.name ?: runs.lastOrNull()?.floor ?: "F7", true); 1 })
                .then(argument("floor", StringArgumentType.word()).executes { show(it.floor(), false); 1 }
                    .then(literal("today").executes { show(it.floor(), true); 1 })
                    .then(literal("player").then(argument("name", StringArgumentType.word()).executes {
                        val f = it.floor(); val n = StringArgumentType.getString(it, "name")
                        summarize("$f with $n", false, runs.filter { r -> r.floor == f && r.party.any { p -> p.equals(n, true) } }); 1
                    }))
                    .then(literal("from").then(argument("start", StringArgumentType.word())
                        .executes { between(it.floor(), StringArgumentType.getString(it, "start"), null); 1 }
                        .then(argument("end", StringArgumentType.word()).executes { between(it.floor(), StringArgumentType.getString(it, "start"), StringArgumentType.getString(it, "end")); 1 })))))
        }
        SubscribeWhile.add(this, ::flush) { com.engineerclient.adr.ADR.runsLogger }
    }

    private fun flush() { pending?.let(::save); pending = null; milestone = 0 }
    private fun save(run: Run) {
        pending = null; runs.add(run); val all = runs.toList(); val path = file
        DiskWrites.write { try { Files.createDirectories(path.parent); Files.writeString(path, gson.toJson(all)) } catch (t: Throwable) { EngineerClient.logger.warn("[ec] runs log save failed", t) } }
    }
    private fun load(): MutableList<Run> = try {
        if (Files.exists(file)) gson.fromJson<MutableList<Run>>(Files.readString(file), object : TypeToken<MutableList<Run>>() {}.type) ?: mutableListOf() else mutableListOf()
    } catch (t: Throwable) { EngineerClient.logger.warn("[ec] runs log read failed", t); mutableListOf() }

    private fun CommandContext<*>.floor() = StringArgumentType.getString(this, "floor").uppercase()
    private fun between(floor: String, start: String, end: String?) {
        val from = runCatching { LocalDate.parse(start) }.getOrNull(); val to = if (end == null) LocalDate.now() else runCatching { LocalDate.parse(end) }.getOrNull()
        if (from == null || to == null) return EngineerClient.msg("§cdates are yyyy-mm-dd.")
        val a = from.toString(); val b = to.toString()
        summarize("$floor $a to $b", false, runs.filter { it.floor == floor && it.date in a..b })
    }
    private fun show(floor: String, today: Boolean) {
        if (!today) return summarize(floor, false, runs.filter { it.floor == floor })
        Thread({ val list = AdrDayRuns.today().filter { it.floor == floor }; EngineerClient.mc.execute { summarize(floor, true, list) } }, "engineerclient-runslog").apply { isDaemon = true }.start()
    }
    private fun summarize(floor: String, today: Boolean, list: List<Run>) {
        if (list.isEmpty()) return EngineerClient.msg("§7no logged $floor runs${if (today) " today" else ""}.")
        val sPlus = list.count { it.rank == "S+" }; val s = list.count { it.rank == "S" }; val timed = list.filter { it.seconds > 0 }
        val fastest = timed.filter { it.rank == "S+" }.minByOrNull { it.seconds }
        EngineerClient.msg("§b$floor${if (today) " today" else ""}§7: §f${list.size} runs §8| §6S+ $sPlus §8| §eS $s §8| §7other ${list.size - sPlus - s}")
        if (timed.isNotEmpty()) EngineerClient.msg("§7avg §f${fmt(timed.sumOf { it.seconds } / timed.size)}§7, fastest S+ §a${fastest?.let { fmt(it.seconds) } ?: "-"}§7, secrets/run §f${"%.1f".format(list.sumOf { it.secrets }.toDouble() / list.size)}")
        val mates = list.flatMap { it.party }.filter { it != EngineerClient.mc.player?.name?.string }.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.take(5)
        if (mates.isNotEmpty()) EngineerClient.msg("§7most played with: " + mates.joinToString("§7, ") { "§f${it.key} §8(${it.value})" })
    }
    private fun fmt(seconds: Int) = "%d:%02d".format(seconds / 60, seconds % 60)
}
