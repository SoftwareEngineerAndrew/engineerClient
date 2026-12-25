package com.engineerclient.misc

import adm.ec.settings.RenderableSetting.Companion.withDependency
import adm.ec.settings.impl.BooleanSetting
import adm.ec.settings.impl.NumberSetting
import adm.ec.events.LevelEvent
import adm.ec.events.TickEvent
import adm.ec.events.core.on
import adm.ec.events.core.SubscribeWhile
import adm.ec.features.impl.dungeon.MageBeam
import net.minecraft.client.Minecraft
import adm.ec.utils.alert
import adm.ec.skyblock.DungeonClass
import adm.ec.skyblock.DungeonUtils
import net.minecraft.world.entity.boss.wither.WitherBoss

// Left Click Mage: boss in melee reach -> left click lands as melee hit, Mage Staff beam dmg lost. Title on entering reach of wither boss
// (Maxor/Storm/Goldor/Necron), Mage only, repeat every repeatTicks. reach = own entity interaction range (3) eye -> nearest hitbox point,
// same test game uses before left-click hit. Witherborn withers + Wither Miners excluded.
object LcmMeleeWarning {
    private val on = BooleanSetting("LCM Melee Warning", false, desc = "As Mage in boss: a title while a wither boss is in melee range.")
    private val playSoundSetting = BooleanSetting("Melee Warning Sound", true, desc = "Play the alert sound with the title.").withDependency { on.value }
    private val repeatSetting = NumberSetting("Melee Warning Repeat", 10, 1..60, 1, desc = "How often the warning shows again while in range.", unit = " ticks").withDependency { on.value }
    private val playSound get() = playSoundSetting.value
    private val repeatTicks get() = repeatSetting.value

    private const val TITLE = "§c§lMELEE RANGE!"

    private var sinceAlert = Int.MAX_VALUE

    private fun reset() { sinceAlert = Int.MAX_VALUE }

    fun install() {
        for (s in listOf(on, playSoundSetting, repeatSetting)) MageBeam.registerSetting(s)
        on<LevelEvent.Load> { reset() }

        on<TickEvent.End> {
            val me = Minecraft.getInstance().player
            if (!MageBeam.enabled || !on.value || me == null || !DungeonUtils.inBoss || DungeonUtils.currentDungeonPlayer.clazz != DungeonClass.MAGE) { reset(); return@on }

            val eye = me.eyePosition
            val reach = me.entityInteractionRange()
            val near = level.getEntitiesOfClass(WitherBoss::class.java, me.boundingBox.inflate(reach + 4.0)) {
                it.isAlive && Witherborn.isBoss(it) && !it.name.string.contains("Miner", true) &&
                    it.boundingBox.distanceToSqr(eye) <= reach * reach
            }.isNotEmpty()

            if (sinceAlert < Int.MAX_VALUE) sinceAlert++
            if (near && sinceAlert >= repeatTicks) { alert(TITLE, playSound = playSound); sinceAlert = 0 }
        }
        SubscribeWhile.add(this, ::reset) { MageBeam.enabled && on.value }
    }
}
