@file:Suppress("unused")

package adm.ec.features.impl.render

object Camera {
    @JvmField var enabled: Boolean = false
    @JvmField var fastSneak: Boolean = false
    @JvmField var instantSneak: Boolean = false
    @JvmField var legacySneakHeight: Boolean = false
    @JvmField var noHurtCamera: Boolean = false
    @JvmField var offsetBlocks: Float = 0f

    @JvmStatic fun fastSneak(): Boolean = fastSneak
    @JvmStatic fun instantSneak(): Boolean = instantSneak
    @JvmStatic fun legacySneakHeight(): Boolean = legacySneakHeight
    @JvmStatic fun noHurtCamera(): Boolean = noHurtCamera
    @JvmStatic fun offsetBlocks(): Float = offsetBlocks
    @JvmStatic fun usesLiveRideAngles(entity: Any?): Boolean = false
    @JvmStatic fun onPassengerTurned(entity: Any?) {}
    @JvmStatic fun onPassengerTurned(entity: Any?, yaw: Float) {}
    @JvmStatic fun zoomFov(fov: Float): Float = adm.ec.features.player.Camera.computeZoomFov(fov)
    @JvmStatic fun onZoomScroll(yOffset: Double): Boolean = adm.ec.features.player.Camera.handleZoomScroll(yOffset)

    @JvmField val ease = Ease()
    class Ease {
        @JvmField var idleSkip: Boolean = true
        @JvmField var idleCalls: Long = 0L
        @JvmField var easeCalls: Long = 0L
    }

    @JvmStatic
    fun zoomTurnScale(): Double = adm.ec.features.player.Camera.turnScale()

    @JvmField val COUNTERS: Array<String> = emptyArray()
    @JvmStatic fun counters(): LongArray = LongArray(0)
    @JvmStatic fun line(): String = "zoom off"
    @JvmStatic fun toJson(): String = "{}"
}
