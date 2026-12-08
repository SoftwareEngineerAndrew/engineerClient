package com.engineerclient

import com.adm.utils.skyblock.dungeon.DungeonListener
import com.adm.utils.skyblock.dungeon.DungeonUtils
import java.lang.invoke.MethodHandles
import java.lang.invoke.MethodType

object CoreCompat {
    private val lookup = MethodHandles.publicLookup()
    private val intT = MethodType.methodType(Int::class.javaPrimitiveType)
    private val batCount by lazy {
        val stats = DungeonListener.DungeonStats::class.java
        runCatching { lookup.findVirtual(stats, "getNumBatsKilled", intT) }.getOrElse { lookup.findVirtual(stats, "getBatKilled", intT) }
    }
    private fun duInt(name: String) = lookup.findVirtual(DungeonUtils::class.java, name, intT).bindTo(DungeonUtils)
    private val neededSecretsHandle by lazy { duInt("getNeededSecretsAmount") }
    private val bonusScoreHandle by lazy { duInt("getGetBonusScore") }
    private val scoreHandle by lazy { duInt("getScore") }
    fun batsKilled(stats: DungeonListener.DungeonStats = DungeonListener.dungeonStats): Int = batCount.invoke(stats) as Int
    fun neededSecretsAmount(): Int = neededSecretsHandle.invoke() as Int
    fun bonusScore(): Int = bonusScoreHandle.invoke() as Int
    fun score(): Int = scoreHandle.invoke() as Int
}
