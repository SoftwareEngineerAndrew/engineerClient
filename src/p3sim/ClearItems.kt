package com.engineerclient.p3sim

// Kept free of Minecraft so they test headlessly.
object ClearItems {
    const val SPIRIT_LEAP = "SPIRIT_LEAP"

    const val INFINILEAP = "INFINITE_SPIRIT_LEAP"

    // 2 s for the InfiniLeap (measured), 5 s for the floor item (its lore). Mage CDR takes 49%, or 74% as the only Mage (DR clears:
    // Berserk/Tank refused to 38-39 ticks, a Mage with another at 18, the only Mage at 1-3). The floor item's with a Mage isn't recorded.
    fun leapCooldownTicks(id: String, mage: Boolean = false, doubled: Boolean = false): Int =
        if (id == SPIRIT_LEAP) 100 else if (mage) Math.round(40 * (1 - if (doubled) 0.74 else 0.49)).toInt() else 40

    fun leapConsumes(id: String): Boolean = id == SPIRIT_LEAP

    // ADS doesn't run these yet, so a click is eaten instead of falling through to vanilla. Both potion ids: the secrets module
    // hands out HEALING_VIII_SPLASH_POTION, a real one carries POTION.
    val INERT: Map<String, String> = mapOf(
        "DUNGEON_DECOY" to "Decoy",
        "INFLATABLE_JERRY" to "Inflatable Jerry",
        "DUNGEON_TRAP" to "Trap",
        "DEFUSE_KIT" to "Defuse Kit",
        "TRAINING_WEIGHTS" to "Training Weights",
        "HEALING_VIII_SPLASH_POTION" to "Healing VIII Splash Potion",
        "POTION" to "Healing VIII Splash Potion",
    )

    fun inertNote(name: String): String = "The $name ability is not in ADS yet."

    // So a held right click doesn't fill the chat.
    const val INERT_NOTE_GAP = 40
}
