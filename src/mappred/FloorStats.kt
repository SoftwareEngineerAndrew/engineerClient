package com.engineerclient.mappred

/** From the complete maps of each floor recorded on ADR (F and M alike). */
object FloorStats {
    // A room on one floor is on every floor above it, so a name first seen higher up that lower floors would have had 5+ times is ruled out.
    val MISSING_1 = setOf("Deathmite", "Wizard", "Buttons", "Lava Ravine", "Withermancer", "Well", "Zodd", "Ice Fill", "Ice Path", "Quiz", "Boulder", "Lower Blaze", "Higher Blaze", "Shadow Assassin", "King Midas")
    val MISSING_2 = setOf("Deathmite", "Wizard", "Buttons", "Lava Ravine", "Withermancer", "Well", "Zodd", "Ice Fill", "Ice Path", "Quiz", "Boulder", "Lower Blaze", "Higher Blaze", "Shadow Assassin", "King Midas")
    val MISSING_3 = setOf("Wizard", "Buttons", "Lava Ravine", "Withermancer", "Zodd", "Ice Fill", "Quiz")
    val MISSING_4 = setOf("Zodd", "Ice Fill")
    val MISSING_5 = setOf("Ice Fill")
    val MISSING_6 = setOf("Ice Fill")
}
