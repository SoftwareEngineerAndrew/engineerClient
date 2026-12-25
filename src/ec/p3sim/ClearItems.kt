package com.engineerclient.p3sim

// Pure (headless tests). From real dungeon recordings.
object ClearItems {
    const val SPIRIT_LEAP = "SPIRIT_LEAP"

    const val INFINILEAP = "INFINITE_SPIRIT_LEAP"

    // Server t. InfiniLeap 2s (measured); floor Spirit Leap 5s (lore; ender pearl x5, same TP window). Mage CDR: 49%, 74% as only Mage
    // (DR: Berserk/Tank refused to 38-39t, menu 39; Mage w/ another refused 18, menu 18; only Mage refused 1-3, menu 13). Floor item w/ Mage unrecorded (5s).
    fun leapCooldownTicks(id: String, mage: Boolean = false, doubled: Boolean = false): Int =
        if (id == SPIRIT_LEAP) 100 else if (mage) Math.round(40 * (1 - if (doubled) 0.74 else 0.49)).toInt() else 40

    // Floor item consumed per leap; InfiniLeap never.
    fun leapConsumes(id: String): Boolean = id == SPIRIT_LEAP

    // Secret items whose ability ADS doesn't run yet: click eaten, not passed to vanilla. Potion: secrets module gives HEALING_VIII_SPLASH_POTION, real carries POTION.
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

    // Held right click doesn't spam chat.
    const val INERT_NOTE_GAP = 40
}
