package com.engineerclient.hud

// A HUD widget's state hash (Module.HUD / withStateHash): a primitive long, so reading it every frame never boxes.
fun interface StateHash {
    fun hash(): Long
}
