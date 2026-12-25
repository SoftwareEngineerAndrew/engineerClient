package adm.ec.features.player

import adm.ec.features.Category
import adm.ec.features.Module
import adm.ec.settings.impl.BooleanSetting
import adm.ec.settings.impl.NumberSetting
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Configures local and optional custom player render scale multipliers along each axis.
 */
object PlayerSize : Module(
    name = "PlayerSize",
    category = Category.RENDER,
    description = "Adjust rendered player model scale along X, Y, and Z axes.",
) {
    val sizeX by NumberSetting("Size X", 1.0f, 0.1..5.0, 0.05, desc = "Horizontal width multiplier.")
    val sizeY by NumberSetting("Size Y", 1.0f, 0.1..5.0, 0.05, desc = "Vertical height multiplier.")
    val sizeZ by NumberSetting("Size Z", 1.0f, 0.1..5.0, 0.05, desc = "Horizontal depth multiplier.")
    val showCustomSizes by BooleanSetting("Show Custom Sizes", false, desc = "Apply registered custom scale overrides for other players.")

    data class ScaleVec(val x: Float, val y: Float, val z: Float)

    private val customByUuid = ConcurrentHashMap<UUID, ScaleVec>()
    private val customByName = ConcurrentHashMap<String, ScaleVec>()

    /** Returns the configured scale vector for the local player when enabled. */
    fun selfScale(): ScaleVec =
        if (enabled) ScaleVec(sizeX, sizeY, sizeZ) else ScaleVec(1f, 1f, 1f)

    /** Returns the effective scale for a player entity by UUID and username. */
    fun scaleFor(uuid: UUID?, name: String?): ScaleVec {
        if (!enabled) return ScaleVec(1f, 1f, 1f)
        val self = mc.player
        if (self != null && (uuid == self.uuid || (name != null && name.equals(self.gameProfile.name, ignoreCase = true)))) {
            return ScaleVec(sizeX, sizeY, sizeZ)
        }
        if (!showCustomSizes) return ScaleVec(1f, 1f, 1f)
        if (uuid != null) customByUuid[uuid]?.let { return it }
        if (name != null) customByName[name.lowercase()]?.let { return it }
        return ScaleVec(1f, 1f, 1f)
    }

    /** Registers or updates a custom scale override for a player UUID. */
    fun setCustomScale(uuid: UUID, x: Float, y: Float, z: Float) {
        customByUuid[uuid] = ScaleVec(x.coerceIn(0.1f, 5f), y.coerceIn(0.1f, 5f), z.coerceIn(0.1f, 5f))
    }

    /** Registers or updates a custom scale override by player name. */
    fun setCustomScale(name: String, x: Float, y: Float, z: Float) {
        customByName[name.lowercase()] = ScaleVec(x.coerceIn(0.1f, 5f), y.coerceIn(0.1f, 5f), z.coerceIn(0.1f, 5f))
    }

    /** Clears all custom scale overrides. */
    fun clearCustomScales() {
        customByUuid.clear()
        customByName.clear()
    }
}
