package com.engineerclient.misc

import adm.ec.features.dungeon.LeapMenu

object LeapScale {
    fun get(): Float = LeapMenu.renderScale.value
}
