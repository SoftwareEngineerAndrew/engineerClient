package com.engineerclient.skyblock.pv

import com.adm.utils.network.WebUtils.InputStreamException
import java.net.ConnectException
import kotlin.test.Test
import kotlin.test.assertEquals

class PvSourceTest {
    @Test fun uuidErrors() {
        assertEquals("Player not found", PvSource.uuidError(InputStreamException("", "u", 404)))
        assertEquals("Player not found", PvSource.uuidError(null))
        assertEquals("Couldn't reach Mojang", PvSource.uuidError(ConnectException()))
        assertEquals("Couldn't reach Mojang", PvSource.uuidError(InputStreamException("", "u", 503)))
    }

    @Test fun loadErrors() {
        assertEquals("Couldn't load profile (HTTP 502)", PvSource.loadError(InputStreamException("<html>long</html>", "https://x/get/abc", 502)))
        assertEquals("No SkyBlock profiles", PvSource.loadError(PvError("No SkyBlock profiles")))
        assertEquals("Couldn't reach the profile API", PvSource.loadError(ConnectException("refused")))
    }
}
