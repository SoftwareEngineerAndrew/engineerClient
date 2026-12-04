package com.engineerclient.party

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PartyChatTest {
    @Test fun knowsHypixelsRefusal() {
        assertTrue(PartyChat.refusal("\n-----\nYou are currently muted for Excessive Swearing.\nYour mute will expire in 6d 23h 59m 58s\n"))
        assertTrue(PartyChat.refusal("Your mute will expire in 29d 23h"))
        assertFalse(PartyChat.refusal("Party > [MVP+] Player: You are currently muted"))
    }

    @Test fun everyRefusedMessageIsLinkedOnce() {
        val u = PartyChat.Unanswered()
        u.sent("old", 0)
        u.sent("Leaped to Player!", 10_000)
        assertEquals(listOf("Leaped to Player!"), u.refused(10_100))
        assertEquals(emptyList(), u.refused(10_110))
        u.sent("At EE2!", 12_000)
        assertEquals(listOf("At EE2!"), u.refused(12_100))
    }

    @Test fun aLaterRefusalIsNotForAMessageThatGotThrough() {
        val u = PartyChat.Unanswered()
        u.sent("At EE2!", 0)
        assertEquals(emptyList(), u.refused(5_000))
    }

    @Test fun onlyPlainText() {
        assertEquals("At EE2!", PartyChat.clean("§cAt EE2!\n"))
        assertNull(PartyChat.clean("!kick Player"))
        assertNull(PartyChat.clean(" §a!kick Player"))
        assertNull(PartyChat.clean("§r \n"))
        assertTrue(PartyChat.clean("あ".repeat(300))!!.toByteArray().size <= 240)
    }
}
