package com.engineerclient.cleargallery

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ClearRejoinTest {
    private val now = 1_700_000_000_000L
    private val clear = Clear("r.jsonl.gz", "F7", now - 600_000, 180_000, false, listOf("Me"), emptyList(), emptyList(), emptyList(),
        lobby = "m12AB", gameTime = 50_000, viewer = null)
    private val savedAt = now - 60_000

    @Test fun sameDungeon() = assertTrue(ClearStore.rejoins(clear, savedAt, "m12AB", 51_000, now))

    @Test fun otherLobby() = assertFalse(ClearStore.rejoins(clear, savedAt, "m99ZZ", 51_000, now))

    @Test fun laterDungeonSameServer() = assertFalse(ClearStore.rejoins(clear, savedAt, "m12AB", 1_000, now))

    @Test fun longAgo() = assertFalse(ClearStore.rejoins(clear, now - 3 * 3_600_000L, "m12AB", 51_000, now))

    @Test fun unknownLobby() = assertFalse(ClearStore.rejoins(clear.copy(lobby = null), savedAt, "m12AB", 51_000, now))
}
