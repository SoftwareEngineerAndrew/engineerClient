package com.engineerclient.practice

// F7/M7 boss room fixed coords. Boxes from FatesLeap PhaseTracker, not re-measured: first suspect if a leap cue fires in wrong section.
// Display timing only (has leap target arrived); roles chat-driven -> wrong box = early/late highlight, never role desync.
object P3Sections {

    // Per section 1-4: x1 y1 z1 x2 y2 z2 (opposite corners).
    private val BOXES = arrayOf(
        doubleArrayOf(113.0, 160.0, 48.0, 89.0, 100.0, 122.0),
        doubleArrayOf(91.0, 160.0, 145.0, 19.0, 100.0, 121.0),
        doubleArrayOf(-6.0, 160.0, 123.0, 19.0, 100.0, 50.0),
        doubleArrayOf(17.0, 160.0, 27.0, 90.0, 100.0, 50.0),
    )

    fun sectionAt(x: Double, y: Double, z: Double): Int {
        BOXES.forEachIndexed { i, b ->
            if (within(x, b[0], b[3]) && within(y, b[1], b[4]) && within(z, b[2], b[5])) return i + 1
        }
        return 0
    }

    private fun within(v: Double, a: Double, b: Double) = v >= minOf(a, b) && v <= maxOf(a, b)
}
