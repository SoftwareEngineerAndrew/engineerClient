package com.adm.features.impl.render

import net.minecraft.world.phys.Vec3

// On AvatarRenderState (AvatarRenderStateSizeMixin): the size this frame's extract resolved, read by scale() and the name tag
// read in EntityRenderer.submitNameDisplay. Plain floats: StateKey keys them, so a size change is never replayed stale.
interface PlayerSizeState {
    fun `ec$setSize`(x: Float, y: Float, z: Float)
    fun `ec$sized`(): Boolean
    fun `ec$sizeX`(): Float
    fun `ec$sizeY`(): Float
    fun `ec$sizeZ`(): Float

    // the raised name tag position, kept while the source position and the height scale stay the same
    fun `ec$tag`(): Vec3?
    fun `ec$tagMatches`(source: Vec3, sizeY: Float): Boolean
    fun `ec$setTag`(source: Vec3, sizeY: Float, tag: Vec3)
}

// On AbstractClientPlayer (AbstractClientPlayerSizeMixin): the size resolved for this player and the PlayerSize.key() it was
// resolved at. Resolved again only when that key moves (a setting write or a new cosmetics list).
interface PlayerSizeMemo {
    // false until the first resolve: every Long is a possible key, so no key value can stand for "never resolved"
    fun `ec$resolved`(): Boolean
    fun `ec$sizeKey`(): Long
    fun `ec$memoX`(): Float
    fun `ec$memoY`(): Float
    fun `ec$memoZ`(): Float
    fun `ec$setMemo`(key: Long, x: Float, y: Float, z: Float)
}

// Player Size's arithmetic, apart from the module so it runs headless (PlayerSizeTest).
object PlayerSizeRules {
    // Odin's: a sized player's name tag sits this far above the attachment, before the height scale
    const val TAG_LIFT = 0.15

    // what a resolved size depends on: every setting write (HudVersions.settings) and the cosmetics list version
    @JvmStatic
    fun key(settingsVersion: Int, cosmetics: Int): Long = (settingsVersion.toLong() shl 32) or (cosmetics.toLong() and 0xFFFFFFFFL)

    @JvmStatic
    fun tagY(y: Double, sizeY: Float): Double = (y + TAG_LIFT) * kotlin.math.abs(sizeY)

    // The drawn name tag of a sized state: from the cache while the source position and height scale are unchanged (no
    // allocation), else built and cached. The source is vanilla's attachment, never a previous result, so it can't compound.
    @JvmStatic
    fun tag(s: PlayerSizeState, attachment: Vec3): Vec3 {
        val sizeY = s.`ec$sizeY`()
        if (s.`ec$tagMatches`(attachment, sizeY)) return s.`ec$tag`()!!
        val tag = Vec3(attachment.x, tagY(attachment.y, sizeY), attachment.z)
        s.`ec$setTag`(attachment, sizeY, tag)
        return tag
    }
}
