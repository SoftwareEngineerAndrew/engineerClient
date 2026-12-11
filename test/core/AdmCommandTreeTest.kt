package com.adm.commands

import com.mojang.brigadier.CommandDispatcher
import com.mojang.brigadier.ParseResults
import com.mojang.brigadier.tree.ArgumentCommandNode
import com.mojang.brigadier.tree.LiteralCommandNode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private typealias CommandNodeAny = com.mojang.brigadier.tree.CommandNode<*>

// The /adm tree Brigadier checks on every registration: no two siblings accept the same input (the chathide literals vs its regex
// text used to, logged as 98+98 ambiguity lines per session), and every chathide form still parses to the node it always reached.
class AdmCommandTreeTest {
    private val source = Any()
    private val dispatcher = CommandDispatcher<Any>().also { mainCommand.register(it) }

    private fun parse(input: String): ParseResults<Any> = dispatcher.parse(input, source)

    private fun nodes(r: ParseResults<Any>) = r.context.lastChild.nodes.map { it.node }

    @Test
    fun admHasNoAmbiguousSiblings() {
        val found = ArrayList<String>()
        dispatcher.findAmbiguities { parent, child, sibling, inputs ->
            val path = dispatcher.getPath(parent)
            if (path.firstOrNull() == "adm") found += "${path.joinToString(" ")}: ${child.name} vs ${sibling.name} on $inputs"
        }
        assertTrue(found.isEmpty(), "ambiguous /adm siblings:\n" + found.joinToString("\n"))
    }

    @Test
    fun chathideFormsParseAsBefore() {
        parse("adm chathide list").let {
            assertFalse(it.reader.canRead(), "list fully parsed")
            assertTrue(it.exceptions.isEmpty())
            val last = nodes(it).last()
            assertTrue(last is LiteralCommandNode<*> && last.literal == "list")
        }
        parse("adm chathide remove 3").let {
            assertFalse(it.reader.canRead())
            val n = nodes(it)
            assertTrue(n[n.size - 2] is LiteralCommandNode<*> && (n[n.size - 2] as LiteralCommandNode<*>).literal == "remove")
            assertTrue(n.last() is ArgumentCommandNode<*, *>)
            assertEquals(3, it.context.lastChild.arguments.getValue("index").result)
        }
        for (regex in listOf("foo bar", "list.*", "removed", "LIST", "^\\[NPC\\] .*")) {
            parse("adm chathide $regex").let {
                assertFalse(it.reader.canRead(), "\"$regex\" fully parsed")
                assertTrue(it.exceptions.isEmpty(), "\"$regex\": ${it.exceptions}")
                val last = nodes(it).last()
                assertTrue(last is ArgumentCommandNode<*, *>, "\"$regex\" reaches the regex text, got ${last.name}")
            }
        }
        // main's explicit "add" form stays as an alias of the bare regex
        parse("adm chathide add foo bar").let {
            assertFalse(it.reader.canRead())
            assertTrue(it.exceptions.isEmpty())
            val n = nodes(it)
            assertTrue(n[n.size - 2] is LiteralCommandNode<*> && (n[n.size - 2] as LiteralCommandNode<*>).literal == "add")
            assertTrue(n.last() is ArgumentCommandNode<*, *>)
        }
        // literal-first, as Brigadier always did: "list foo" stops after the literal with "foo" unparsed (an error when run)
        parse("adm chathide list foo").let {
            assertTrue(it.reader.canRead())
            assertEquals("list", (nodes(it).last() as LiteralCommandNode<*>).literal)
        }
    }

    @Test
    fun textAfterLiteralsRejectsOnlyWholeSiblingWords() {
        val chathide = dispatcher.root.getChild("adm").getChild("chathide")
        val text = chathide.children.single { it is ArgumentCommandNode<*, *> }
        // protected: the check Brigadier's findAmbiguities runs (ArgumentCommandNode parses the input with the node's argument type)
        val valid = com.mojang.brigadier.tree.CommandNode::class.java.getDeclaredMethod("isValidInput", String::class.java).apply { isAccessible = true }
        fun CommandNodeAny.isValidInput(input: String) = valid.invoke(this, input) as Boolean
        assertFalse(text.isValidInput("list"))
        assertFalse(text.isValidInput("remove"))
        assertFalse(text.isValidInput("remove 2"))
        assertFalse(text.isValidInput("add"))
        assertTrue(text.isValidInput("added"))
        assertTrue(text.isValidInput("list.*"))
        assertTrue(text.isValidInput("removed"))
        assertTrue(text.isValidInput("my list"))
    }
}
