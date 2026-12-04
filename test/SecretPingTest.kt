package com.engineerclient

import com.engineerclient.dungeonpack.pack.secrets.SecretPack
import com.engineerclient.dungeonpack.pack.secrets.SecretSpawn
import com.engineerclient.dungeonpack.pack.secrets.SecretType
import com.engineerclient.secretping.BoomEcho
import com.engineerclient.secretping.ClickEcho
import com.engineerclient.secretping.ClickEcho.Kind
import com.engineerclient.secretping.SpawnWatch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SecretPingTest {
    private fun SpawnWatch.at(x: Double, tick: Int, inRoom: Boolean = false) = step(x, 70.0, 0.0, inRoom, tick)

    @Test fun reachIsFromTheCornerAndOpen() {
        val w = SpawnWatch(0, 70, 0, 10)
        w.at(10.0, 0); assertFalse(w.coming)
        w.at(-9.99, 1); assertTrue(w.coming)
    }

    @Test fun aSecretThatComesWithItsRoomNeedsYouInIt() {
        val w = SpawnWatch(0, 70, 0, null)
        w.at(0.0, 0); assertFalse(w.coming)
        w.at(50.0, 1, inRoom = true); assertTrue(w.coming)
    }

    @Test fun oneThatNeverComesShowsOnceUntilYouLeave() {
        val w = SpawnWatch(0, 70, 0, 10)
        w.at(0.0, 0)
        w.at(50.0, 1); assertTrue(w.coming)
        for (t in 2..200) w.at(0.0, t)
        assertFalse(w.coming)
        w.at(50.0, 201); w.at(0.0, 202)
        assertTrue(w.coming)
    }

    @Test fun shownOnceATickAfterTheClickAndTheServersIsDropped() {
        val e = ClickEcho()
        e.click(Kind.CHEST, 1, 2, 3, 10)
        e.click(Kind.CHEST, 1, 2, 3, 10)
        assertNull(e.due(10))
        assertNotNull(e.due(11))
        assertNull(e.due(11))
        assertFalse(e.heard(Kind.CHEST, 9, 2, 3))
        assertFalse(e.heard(Kind.ESSENCE))
        assertTrue(e.heard(Kind.CHEST, 1, 2, 3))
        assertTrue(e.heard(Kind.CHEST, 1, 2, 3))
        assertFalse(e.unanswered(e.over(10 + ClickEcho.KEPT_TICKS)!!))
        assertFalse(e.heard(Kind.CHEST, 1, 2, 3))
    }

    @Test fun aQuickerServerPlaysItsOwn() {
        val e = ClickEcho()
        e.click(Kind.ESSENCE, 1, 2, 3, 10)
        assertFalse(e.heard(Kind.ESSENCE))
        assertNull(e.due(11))
        assertFalse(e.heard(Kind.ESSENCE, 1, 2, 3))
    }

    @Test fun aClickThatDidntCountIsTakenBack() {
        val e = ClickEcho()
        e.click(Kind.CHEST, 1, 2, 3, 10)
        assertNull(e.refused(Kind.CHEST))
        assertNull(e.due(11))
        e.click(Kind.CHEST, 1, 2, 3, 12)
        e.due(13)
        assertEquals(1, e.refused(Kind.CHEST)?.x)
        e.click(Kind.CHEST, 1, 2, 3, 20)
        e.due(21)
        assertNull(e.over(59))
        assertTrue(e.unanswered(e.over(60)!!))
    }

    @Test fun aSuperboomIsHeardOnce() {
        val b = BoomEcho()
        assertTrue(b.click(1, 2, 3, 10))
        assertFalse(b.heard(1, 2, 4))
        assertTrue(b.heard(1, 2, 3))
        assertFalse(b.heard(1, 2, 3))
    }

    @Test fun superboomClicksInsideTheGateDoNothing() {
        val b = BoomEcho()
        assertTrue(b.click(1, 2, 3, 10))
        assertFalse(b.click(5, 2, 3, 17))
        assertFalse(b.heard(5, 2, 3))
        assertTrue(b.click(5, 2, 3, 18))
        assertTrue(b.heard(1, 2, 3))
        assertTrue(b.heard(5, 2, 3))
    }

    @Test fun aSuperboomTheServerNeverAnsweredIsForgotten() {
        val b = BoomEcho()
        b.click(1, 2, 3, 10)
        b.click(5, 2, 3, 10 + BoomEcho.KEPT_TICKS)
        assertFalse(b.heard(1, 2, 3))
    }

    @Test fun everySiteThatComesCanBeDrawn() {
        for ((id, d) in SecretPack.bundled.designs) for (s in d.sites) {
            if (s.type != SecretType.CHEST && s.type != SecretType.ESSENCE) continue
            if (s.type == SecretType.CHEST) assertNotNull(s.facings, "$id ${s.id}") else assertNotNull(s.turns, "$id ${s.id}")
            if (s.spawn == SecretSpawn.APPROACH) assertNotNull(s.radius, "$id ${s.id}")
        }
        val locked = SecretPack.bundled.design("Pillars")!!.sites.single()
        assertEquals(SecretType.LOCKED_CHEST, locked.type)
        assertNotNull(locked.lever)
    }
}
