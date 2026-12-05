package com.engineerclient.mappred

// From complete maps per floor recorded on ADR (F+M).
object FloorStats {
    // Names never on floor N. Room on floor N is on all higher floors -> excluded = first seen higher where floors <=N would expect >=5 sightings.
    val MISSING_1 = setOf("Deathmite", "Wizard", "Buttons", "Lava Ravine", "Withermancer", "Well", "Zodd", "Ice Fill", "Ice Path", "Quiz", "Boulder", "Lower Blaze", "Higher Blaze", "Shadow Assassin", "King Midas")
    val MISSING_2 = setOf("Deathmite", "Wizard", "Buttons", "Lava Ravine", "Withermancer", "Well", "Zodd", "Ice Fill", "Ice Path", "Quiz", "Boulder", "Lower Blaze", "Higher Blaze", "Shadow Assassin", "King Midas")
    val MISSING_3 = setOf("Wizard", "Buttons", "Lava Ravine", "Withermancer", "Zodd", "Ice Fill", "Quiz")
    val MISSING_4 = setOf("Zodd", "Ice Fill")
    val MISSING_5 = setOf("Ice Fill")
    val MISSING_6 = setOf("Ice Fill")
}
