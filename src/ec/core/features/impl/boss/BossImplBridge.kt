@file:Suppress("unused", "UNUSED_PARAMETER")

package adm.ec.features.impl.boss

import adm.ec.features.Module

object DragonDamage {
    const val DAMAGE = 0L
    @JvmStatic fun heard(text: String): Boolean = false
}

object MelodyMessage : Module("Melody Message") {
    @JvmStatic fun socketMelody(): Boolean = false
}

object ExtraStats : Module("Extra Stats")
