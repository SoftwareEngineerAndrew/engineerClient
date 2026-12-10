package com.engineerclient.skyblock

import com.engineerclient.EngineerClient
import com.engineerclient.misc.DiskWrites
import com.google.gson.GsonBuilder
import com.google.gson.reflect.TypeToken
import com.mojang.brigadier.CommandDispatcher
import com.mojang.brigadier.StringReader
import com.mojang.brigadier.arguments.ArgumentType
import com.mojang.brigadier.arguments.StringArgumentType
import com.mojang.brigadier.exceptions.CommandSyntaxException
import com.mojang.brigadier.exceptions.SimpleCommandExceptionType
import com.mojang.brigadier.context.CommandContext
import net.minecraft.network.chat.Component
import com.adm.events.LevelEvent
import com.adm.events.MessageEvent
import com.adm.events.core.SubscribeWhile
import com.adm.events.core.on
import com.adm.utils.skyblock.dungeon.DungeonUtils
import net.fabricmc.fabric.api.client.command.v2.ClientCommands.argument
import net.fabricmc.fabric.api.client.command.v2.ClientCommands.literal
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback
import java.nio.file.Files
import java.time.LocalDate

// ADR Runs Logger setting: saves every finished run; /runslog <floor> shows stats
object RunsLogger {
    data class Run(
        val date: String = "",
        val at: Long = 0,
        val floor: String = "",
        val seconds: Int = 0,
        val score: Int = 0,
        val rank: String = "",
        val deaths: Int = 0,
        val secrets: Int = 0,
        val pb: Boolean = false,
        val party: List<String> = emptyList(),
        val classes: List<String>? = null,
        val milestone: Int = 0,
    )

    private val file get() = EngineerClient.mc.gameDirectory.toPath().resolve("config").resolve("engineerclient").resolve("runs-log.json")
    private val gson = GsonBuilder().create()
    private val runs: MutableList<Run> by lazy { load() }

    private val scoreRegex = Regex("^\\s*Team Score: (\\d+) \\((.{1,2})\\)")
    private val defeatedRegex = Regex("^\\s*☠ Defeated .+ in (?:(\\d+)h )?(?:(\\d+)m )?(\\d+)s( \\(NEW RECORD!\\))?$")

    private val colorCode = Regex("§.")
    private val milestoneRegex = Regex("^\\w+ Milestone ([❶❷❸❹❺❻❼❽❾]):")

    private var pending: Run? = null
    private var milestone = 0

    fun install() {
        on<MessageEvent.Chat>(gate = com.adm.events.core.GateState.DUNGEON) {
            if (!DungeonUtils.inDungeons) return@on
            val text = message.replace(colorCode, "")
            milestoneRegex.find(text)?.let { m ->
                milestone = m.groupValues[1][0] - '❶' + 1
                return@on
            }
            scoreRegex.find(text)?.let { m ->
                if (pending != null) return@on
                pending = Run(
                    date = LocalDate.now().toString(),
                    at = System.currentTimeMillis(),
                    floor = DungeonUtils.floor?.name ?: "?",
                    score = m.groupValues[1].toInt(),
                    rank = m.groupValues[2],
                    deaths = DungeonUtils.deathCount,
                    secrets = DungeonUtils.secretCount,
                    party = DungeonUtils.dungeonTeammates.map { it.name },
                    classes = DungeonUtils.dungeonTeammates.map { it.clazz.name },
                    milestone = milestone,
                )
                return@on
            }
            defeatedRegex.find(text)?.let { m ->
                val run = pending ?: return@on
                val (h, min, s) = (1..3).map { m.groupValues[it].toIntOrNull() ?: 0 }
                save(run.copy(seconds = h * 3600 + min * 60 + s, pb = m.groupValues[4].isNotEmpty()))
            }
        }
        on<LevelEvent.Unload> { flush() }

        ClientCommandRegistrationCallback.EVENT.register { dispatcher, _ -> registerCommands(dispatcher) }
        SubscribeWhile.add(this, ::flush) { com.engineerclient.adr.ADR.runsLogger }
    }

    private val FLOOR_TODAY_CONFLICT = SimpleCommandExceptionType(Component.literal("Reserved subcommand: today"))

    // Word argument that rejects the sibling literal "today" so Brigadier reports no command-tree ambiguity.
    private object FloorArgument : ArgumentType<String> {
        private val EXAMPLES = listOf("F7", "M7")
        override fun parse(reader: StringReader): String {
            val word = reader.readUnquotedString()
            if (word.equals("today", ignoreCase = true)) throw FLOOR_TODAY_CONFLICT.createWithContext(reader)
            return word
        }
        override fun getExamples(): Collection<String> = EXAMPLES
    }

    internal fun <S> registerCommands(dispatcher: CommandDispatcher<S>) {
        @Suppress("UNCHECKED_CAST")
        fun lit(name: String) = com.mojang.brigadier.builder.LiteralArgumentBuilder.literal<S>(name)
        fun <T> arg(name: String, type: ArgumentType<T>) = com.mojang.brigadier.builder.RequiredArgumentBuilder.argument<S, T>(name, type)
        fun src(ctx: CommandContext<S>) = ctx as CommandContext<net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource>
        dispatcher.register(lit("runslog")
            .executes { show(DungeonUtils.floor?.name ?: runs.lastOrNull()?.floor ?: "F7", false); 1 }
            .then(lit("today").executes { show(DungeonUtils.floor?.name ?: runs.lastOrNull()?.floor ?: "F7", true); 1 })
            .then(arg("floor", FloorArgument)
                .executes { show(StringArgumentType.getString(it, "floor").uppercase(), false); 1 }
                .then(lit("today").executes { show(StringArgumentType.getString(it, "floor").uppercase(), true); 1 })
                .then(lit("player").then(arg("name", StringArgumentType.word()).executes {
                    val floor = StringArgumentType.getString(it, "floor").uppercase()
                    val name = StringArgumentType.getString(it, "name")
                    summarize("$floor with $name", false, runs.filter { r -> r.floor == floor && r.party.any { p -> p.equals(name, true) } })
                    1
                }))
                .then(lit("from").then(arg("start", StringArgumentType.word())
                    .executes { between(src(it).floor(), StringArgumentType.getString(it, "start"), null); 1 }
                    .then(arg("end", StringArgumentType.word())
                        .executes { between(src(it).floor(), StringArgumentType.getString(it, "start"), StringArgumentType.getString(it, "end")); 1 })))))
    }

    private fun flush() {
        pending?.let { save(it) }
        pending = null
        milestone = 0
    }

    private fun save(run: Run) {
        pending = null
        runs.add(run)
        val all = runs.toList()
        val path = file
        DiskWrites.write {
            try {
                Files.createDirectories(path.parent)
                Files.writeString(path, gson.toJson(all))
            } catch (t: Throwable) {
                EngineerClient.logger.warn("[ec] runs log save failed", t)
            }
        }
    }

    private fun load(): MutableList<Run> = try {
        if (Files.exists(file)) gson.fromJson<MutableList<Run>>(Files.readString(file), object : TypeToken<MutableList<Run>>() {}.type) ?: mutableListOf()
        else mutableListOf()
    } catch (t: Throwable) {
        EngineerClient.logger.warn("[ec] runs log read failed", t)
        mutableListOf()
    }

    private fun com.mojang.brigadier.context.CommandContext<*>.floor() = StringArgumentType.getString(this, "floor").uppercase()

    // inclusive both ends; saved yyyy-mm-dd strings sort like dates
    private fun between(floor: String, start: String, end: String?) {
        val from = runCatching { LocalDate.parse(start) }.getOrNull()
        val to = if (end == null) LocalDate.now() else runCatching { LocalDate.parse(end) }.getOrNull()
        if (from == null || to == null) return EngineerClient.msg("§cdates are yyyy-mm-dd.")
        val a = from.toString(); val b = to.toString()
        summarize("$floor $a to $b", false, runs.filter { it.floor == floor && it.date >= a && it.date <= b })
    }

    // all time from log; today from ADR recordings, read off game thread
    private fun show(floor: String, today: Boolean) {
        if (!today) return summarize(floor, false, runs.filter { it.floor == floor })
        Thread({
            val list = AdrDayRuns.today().filter { it.floor == floor }
            EngineerClient.mc.execute { summarize(floor, true, list) }
        }, "engineerclient-runslog").apply { isDaemon = true }.start()
    }

    private fun summarize(floor: String, today: Boolean, list: List<Run>) {
        if (list.isEmpty()) return EngineerClient.msg("§7no logged $floor runs${if (today) " today" else ""}.")
        val sPlus = list.count { it.rank == "S+" }
        val s = list.count { it.rank == "S" }
        val timed = list.filter { it.seconds > 0 }
        val fastest = list.filter { it.rank == "S+" && it.seconds > 0 }.minByOrNull { it.seconds }
        EngineerClient.msg("§b$floor${if (today) " today" else ""}§7: §f${list.size} runs §8| §6S+ $sPlus §8| §eS $s §8| §7other ${list.size - sPlus - s}")
        if (timed.isNotEmpty()) EngineerClient.msg("§7avg §f${fmt(timed.sumOf { it.seconds } / timed.size)}§7, fastest S+ §a${fastest?.let { fmt(it.seconds) } ?: "-"}§7, secrets/run §f${"%.1f".format(list.sumOf { it.secrets }.toDouble() / list.size)}")
        val mates = list.flatMap { it.party }.filter { it != EngineerClient.mc.player?.name?.string }.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.take(5)
        if (mates.isNotEmpty()) EngineerClient.msg("§7most played with: " + mates.joinToString("§7, ") { "§f${it.key} §8(${it.value})" })
    }

    private fun fmt(seconds: Int) = "%d:%02d".format(seconds / 60, seconds % 60)
}
