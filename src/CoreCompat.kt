package com.engineerclient

import com.adm.utils.skyblock.dungeon.DungeonListener
import com.adm.utils.skyblock.dungeon.DungeonUtils
import java.lang.invoke.MethodHandle
import java.lang.invoke.MethodHandles
import java.lang.invoke.MethodType

// Sole place for ADM version diffs (0.3.7 vs 0.4.0); mod requires 0.4.0.
object CoreCompat {

    // ADM 0.4.0: batKilled->Boolean, count -> numBatsKilled; <=0.3.7 batKilled=count. Looked up on DungeonStats (DungeonUtils getters just forward).
    private val batCount: MethodHandle by lazy {
        val lookup = MethodHandles.publicLookup()
        val stats = DungeonListener.DungeonStats::class.java
        runCatching { lookup.findVirtual(stats, "getNumBatsKilled", MethodType.methodType(Int::class.javaPrimitiveType)) }
            .getOrElse { lookup.findVirtual(stats, "getBatKilled", MethodType.methodType(Int::class.javaPrimitiveType)) }
    }

    fun batsKilled(stats: DungeonListener.DungeonStats = DungeonListener.dungeonStats): Int = batCount.invoke(stats) as Int

    // DungeonUtils score getters are inline -> direct call compiles 0.3.7 body (int batKilled) in; invoke real getters to run installed ADM body.
    private fun dungeonUtilsInt(getter: String): MethodHandle =
        MethodHandles.publicLookup().findVirtual(DungeonUtils::class.java, getter, MethodType.methodType(Int::class.javaPrimitiveType))
            .bindTo(DungeonUtils)

    private val neededSecretsHandle by lazy { dungeonUtilsInt("getNeededSecretsAmount") }
    private val bonusScoreHandle by lazy { dungeonUtilsInt("getGetBonusScore") }
    private val scoreHandle by lazy { dungeonUtilsInt("getScore") }

    fun neededSecretsAmount(): Int = neededSecretsHandle.invoke() as Int

    fun bonusScore(): Int = bonusScoreHandle.invoke() as Int

    fun score(): Int = scoreHandle.invoke() as Int
}
