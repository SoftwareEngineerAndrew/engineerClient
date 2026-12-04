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

    @Test fun theRefusedMessageIsNotLost() {
        val m = PartyChat.Mute()
        m.sent("old", 0)
        m.sent("Leaped to Player!", 10_000)
        assertFalse(m.muted(10_100))
        assertEquals(listOf("Leaped to Player!"), m.refused(10_100))
        assertTrue(m.muted(10_101))
        assertEquals(emptyList(), m.refused(10_200))
    }

    @Test fun chatIsTriedAgainLater() {
        val m = PartyChat.Mute()
        m.refused(0)
        assertTrue(m.muted(29 * 60_000L))
        assertFalse(m.muted(30 * 60_000L))
    }

    @Test fun aLineOfYoursEndsTheMute() {
        val m = PartyChat.Mute()
        m.refused(0)
        m.over()
        assertFalse(m.muted(1))
        assertEquals("Player", PartyChat.speaker("Party > [MVP+] Player: hi"))
        assertEquals("Player", PartyChat.speaker("Party > Player: Other: hi"))
        assertNull(PartyChat.speaker("Guild > Player: hi"))
        assertNull(PartyChat.speaker("From Player: Party > Player: hi"))
    }

    @Test fun onlyPlainText() {
        assertEquals("At EE2!", PartyChat.clean("§cAt EE2!\n"))
        assertNull(PartyChat.clean("!kick Player"))
        assertNull(PartyChat.clean(" §a!kick Player"))
        assertNull(PartyChat.clean("§r \n"))
        assertTrue(PartyChat.clean("あ".repeat(300))!!.toByteArray().size <= 240)
    }
}
