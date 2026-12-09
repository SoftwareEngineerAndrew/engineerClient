package com.engineerclient.pov

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

// Room piece decodes that finish after their run ended: dropped (the run's pieces are freed at run end) unless the new run asked
// for the very same key while it was in flight (get() swallowed that request), in which case it is adopted, not re-decoded.
class PieceArrivalTest {
    @Test
    fun currentRunAndArenaDecodesAlwaysUpload() {
        for (adopt in listOf(true, false)) for (wanted in listOf(true, false))
            assertEquals(PiecePool.ARRIVAL_UPLOAD, PiecePool.arrival(stale = false, adopt = adopt, wantedByNewRun = wanted))
    }

    @Test
    fun endedRunDecodeIsAdoptedOnlyWhenTheNewRunAskedForIt() {
        assertEquals(PiecePool.ARRIVAL_ADOPT, PiecePool.arrival(stale = true, adopt = true, wantedByNewRun = true))
        assertEquals(PiecePool.ARRIVAL_DROP, PiecePool.arrival(stale = true, adopt = true, wantedByNewRun = false))
        // A/B off = old behaviour: always dropped
        assertEquals(PiecePool.ARRIVAL_DROP, PiecePool.arrival(stale = true, adopt = false, wantedByNewRun = true))
        assertTrue(PiecePool.adoptInFlightDecodes, "adoption on by default")
    }

    // L5: a run end keeps arena pieces, carries room pieces once, frees what a whole run didn't adopt
    @Test
    fun runEndCarriesRoomPiecesOneRun() {
        assertEquals(PiecePool.RUN_END_KEEP, PiecePool.runEnd(positional = false, free = true, carryOn = true, carriedAlready = false))
        assertEquals(PiecePool.RUN_END_KEEP, PiecePool.runEnd(positional = true, free = false, carryOn = true, carriedAlready = false))
        assertEquals(PiecePool.RUN_END_CARRY, PiecePool.runEnd(positional = true, free = true, carryOn = true, carriedAlready = false))
        assertEquals(PiecePool.RUN_END_FREE, PiecePool.runEnd(positional = true, free = true, carryOn = true, carriedAlready = true))
        assertEquals(PiecePool.RUN_END_FREE, PiecePool.runEnd(positional = true, free = true, carryOn = false, carriedAlready = false))
    }
}
