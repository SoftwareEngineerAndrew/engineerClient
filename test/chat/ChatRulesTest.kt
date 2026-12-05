package com.engineerclient.chat

import java.util.regex.Pattern
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ChatRulesTest {
    private val bundled = ChatRules.bundled()

    // reference: rule-by-rule loop the matcher replaced
    private fun slow(rules: ChatRules, text: String): String? {
        val all = rules.custom.map { Triple(Pattern.compile(it.regex), it.action == "block", "custom ${it.regex}") to false } +
            rules.block.map { Triple(Pattern.compile(it.regex), true, it.template) to true }
        for ((r, anchored) in all) {
            val m = r.first.matcher(text)
            if (if (anchored) m.matches() else m.find()) return if (r.second) r.third else null
        }
        return null
    }

    private fun oldStrip(text: String) = Regex("""\s\(\d+\)$""").replace(Regex("§.").replace(text, "").trim(), "")

    private val examples = listOf(
        "[BOSS] Maxor: WELL WELL WELL", "Zombie hit you for 1,234.5 damage.", "ESSENCE! Steve found a Wither Essence!",
        "Steve found a Wither Essence! Everyone gains an extra essence!", "Steve formed a tether with Alex!", "CHARM! You charmed a Prince",
        "Wither Impact is now available!", "Your Healer ULTIMATE Wish is now available!", "Used Ragnarok!",
        "Your Ice Spray is currently on cooldown for 2 more seconds.", "This ability is on cooldown for 3s.",
        "You are already channeling this ability!", "[Bazaar] Executing instant buy...", "----------------------", "▬▬▬▬▬▬▬▬▬▬▬▬",
        "[MVP+] Steve has obtained Wither Key!", "Steve has obtained Superboom TNT!", "[Devonian] Switched leaderboard category",
        "[NPC] Mort: Good luck.", "RARE REWARD! Necron's Handle", "OBSIDIAN CHEST REWARDS", "[Mage] Steve -> Alex",
        "Your Mage stats are doubled because you are the only player using this class!", "[SKULL] Steve",
        "You earned 120 GEXP from playing SkyBlock!", "A mystical force in this room prevents you from using that ability!",
        "[WATCHDOG ANNOUNCEMENT]", "Watchdog has banned 1,200 players in the last 7 days.", "Staff have banned an additional 3,000",
        "Blacklisted modifications are a bannable offense!", "Link looks suspicious? - Don't click it!", "being stolen!",
        "Latest update: SkyBlock 0.23", "You cannot use abilities here.", "You cannot invite that player.", "You cannot message that player.",
        "Party > [MVP+] Steve: Bat Killed!", "Party > Steve: Mimic Killed", "Party > [VIP] Alex: [Skyblocker] Crypts: 3/5",
        "Party > Alex: [Skyblocker] 300 Score Reached!", "Party > Alex: [Skyblocker] We only have 2 crypts out of 5 we need more!",
        "+120 Catacombs Experience", "BUFF! You have gained Healing", "DUNGEON BUFF! Steve found a Blessing", "A Blessing of Power was picked up!",
        "Also granted you +3 Strength", "Granted you +2 Defense", "◕ You picked up a Rune", "1 item was stashed away!",
        "You have 3 items in your item stash", ">>> CLICK HERE to pick them up! <<<", "(This totals 4 types of items stashed!)",
        "Blaze hit you for 300 true damage!", "hitting you for 12 damage.", "Steve opened a WITHER door!", "The BLOOD DOOR has been opened!",
        "Your Explosive Shot hit 3 enemies for 12,345,678,901 damage", "Your Explosive Shot hit 3 enemies for 1,234 damage.",
        "Your Implosion hit 2 enemies for 100,000 damage.", "Your Implosion hit 1 enemy!", "Sending to server mini12A...",
        "Request join for Dungeon Hub #3...", "Warping...", "Already connecting to this server!", "Kicked whilst connecting to SB",
        "Queuing for The Catacombs", "Queing...", "I'm already sending you to SkyBlock!", "Attempting to add you to the party...",
        "[STATUE] Oruo the Omniscient: Steve answered Question #1 correctly!", "[STATUE] Oruo the Omniscient: I am Oruo",
        "[STATUE] Oruo the Omniscient: One more question!", "RARE DROP! Ancient Rose", "Healer Milestone ❸: You have healed 100k",
        "[Sacks] +32 items.", "Moved 64 Ender Pearl from your Sacks to your inventory.", "Hello there", "", "a", "Party > Steve: hi",
        "[NPC] Centauri: hello", "You hear something", "Party > [MVP++] Steve: Watcher will move in 1m 2.5s.",
        "multi\nline\nmessage", "Woah slow down", "Odin » Teleporting to Alex", "§", "  ",
    )

    private fun fromTemplates(rules: ChatRules): List<String> = rules.block.flatMap { b ->
        val t = b.template.replace("<name>", "Steve_12").replace("#", "1,234").replace("<time>", "1m 3s")
            .replace("<uuid>", "01234567-89ab-cdef-0123-456789abcdef").replace("<profile>", "Apple").replace("\\n", "\n")
        listOf(t.replace("[RANK] ", "[MVP+] "), t.replace("[RANK] ", ""), t.replace("\n", "\\n"))
    }

    private fun mutate(lines: List<String>, rnd: Random): List<String> = lines.flatMap { s ->
        val out = mutableListOf(s, "$s extra", "x$s", s.uppercase(), s.lowercase(), " $s")
        if (s.isNotEmpty()) {
            out += s.dropLast(1); out += s.drop(1)
            val i = rnd.nextInt(s.length)
            out += s.substring(0, i) + s.substring(i + 1)
            out += s.substring(0, i) + "Z" + s.substring(i)
        }
        out
    }

    private fun lines(rules: ChatRules): List<String> = mutate(examples + fromTemplates(rules), Random(7))

    private fun assertSame(rules: ChatRules) {
        val all = lines(rules)
        var hidden = 0
        for (line in all) {
            val want = slow(rules, line)
            assertEquals(want, rules.hides(line), "line: $line")
            if (want != null) hidden++
        }
        assertTrue(hidden > all.size / 10, "too few lines hidden to mean anything: $hidden of ${all.size}")
    }

    @Test fun bundledMatchesOldLoop() {
        assertTrue(bundled.size > 100)
        assertSame(bundled)
    }

    @Test fun mostRulesGetALiteral() {
        val keyed = (bundled.custom.map { it.regex to false } + bundled.block.map { it.regex to true })
            .count { (re, anchored) -> ChatRules.literals(re, anchored).let { it.first.isNotEmpty() || it.second != null } }
        assertTrue(keyed > bundled.size * 3 / 4, "$keyed of ${bundled.size}")
    }

    @Test fun trickyUserRulesMatchOldLoop() {
        val own = listOf(
            "^Steve", "^(?:Party|Guild) > ", "a+b", "ab?c", "^ab*c", "x{2}y", "^\\Qa.b\\E", "^\\[MVP\\+\\] ", "(?i)^hello", "^[\\]]x",
            "^[^]a]b", "found(?= a)", "^You (?!cannot)", "^a|^b", "\\d+ damage", "^\\w+ is now ready!$", "^.Party", "^Woah\\b",
            "^\\u0041", "\\p{Lu}arty", "^Odin \\x{bb}", "(a)\\1", "^[a-z&&[^x]]+ is", "^(?<n>Steve) ", "^\\(This", "end$",
        ).map { ChatRules.Custom(it, if (it.length % 3 == 0) "show" else "block") }
        val user = ChatRules(own, listOf(ChatRules.Block("^Hello\\ there$", "Hello there")))
        assertTrue(user.invalid.isEmpty(), "${user.invalid}")
        assertSame(ChatRules.merged(user, bundled))
    }

    @Test fun stripMatchesOldRegexes() {
        val samples = listOf(
            "§aHello§r", "  §6[BOSS]§r Maxor: hi  ", "Line (3)", "Line  (12)", "Line(3)", "Line (x)", "Line ()", "(3)", " (3)", "a (3)\u0085",
            "§", "abc§", "§\nx", "§§a", "§😀x", "a\tb (44)", "a (4)", "  ", "", "a (3) (4)", "a (03)", "§l§kx (5)§r",
            "multi\nline (2)", "x  (3)", "end (1)\n", "§\u0085(1)",
        )
        for (s in samples) assertEquals(oldStrip(s), ChatRules.strip(s), "strip: $s")
        val rnd = Random(3)
        val alphabet = "ab §()0123 \n\t\u0085(9)"
        repeat(5000) {
            val s = String(CharArray(rnd.nextInt(12)) { alphabet[rnd.nextInt(alphabet.length)] })
            assertEquals(oldStrip(s), ChatRules.strip(s), "strip: ${s.replace("\n", "\\n")}")
        }
    }
}
