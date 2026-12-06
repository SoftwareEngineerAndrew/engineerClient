package com.engineerclient.skyblock.pv

import com.google.gson.stream.JsonReader
import java.util.zip.GZIPInputStream

object PvFixture {
    const val UUID = "00000000000000000000000000000001"

    fun stream() = GZIPInputStream(PvFixture::class.java.getResourceAsStream("/pv/profile.json.gz")!!).bufferedReader()

    fun reader() = JsonReader(stream())
}
