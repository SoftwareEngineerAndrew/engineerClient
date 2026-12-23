package adm.features.screens

import adm.mixin.SpriteContentsAccessor
import adm.mixin.TextureAtlasSpriteAccessor
import com.mojang.blaze3d.platform.NativeImage
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.renderpearl.api.commands.CommandEncoder
import com.mojang.renderpearl.api.textures.GpuTexture
import net.minecraft.client.renderer.texture.TextureAtlasSprite
import org.lwjgl.system.MemoryUtil

object FastAtlas {
    @JvmStatic
    fun uploadStaticBatched(
        texture: GpuTexture?,
        sprites: List<TextureAtlasSprite>,
        atlasW: Int,
        atlasH: Int,
        maxMipLevel: Int,
    ): Boolean {
        if (texture == null || atlasW <= 0 || atlasH <= 0) return false
        val statics = ArrayList<TextureAtlasSprite>(sprites.size)
        for (s in sprites) {
            if (s.isAnimated) continue
            val mips = (s.contents() as SpriteContentsAccessor).`adm$byMipLevel`() ?: return false
            if (mips.size <= maxMipLevel) return false
            if (mips[0].format() != NativeImage.Format.RGBA) return false
            statics.add(s)
        }
        if (statics.isEmpty()) return true

        val encoder = RenderSystem.getDevice().createCommandEncoder()
        for (mip in 0..maxMipLevel) {
            val mipW = (atlasW ushr mip).coerceAtLeast(1)
            val mipH = (atlasH ushr mip).coerceAtLeast(1)
            val img = NativeImage(NativeImage.Format.RGBA, mipW, mipH, true)
            try {
                val dstPtr = img.pointer
                val dstStride = mipW.toLong() * 4L
                val pack: (TextureAtlasSprite) -> Unit = { sprite ->
                    val contents = sprite.contents()
                    val src = (contents as SpriteContentsAccessor).`adm$byMipLevel`()[mip]
                    val padding = (sprite as TextureAtlasSpriteAccessor).`adm$padding`()
                    val sw = (contents.width() ushr mip).coerceAtLeast(1).coerceAtMost(src.width)
                    val sh = (contents.height() ushr mip).coerceAtLeast(1).coerceAtMost(src.height)
                    blitPadded(
                        srcPtr = src.pointer,
                        srcStride = src.width.toLong() * 4L,
                        sw = sw,
                        sh = sh,
                        dstPtr = dstPtr,
                        dstStride = dstStride,
                        dstW = mipW,
                        dstH = mipH,
                        dx = sprite.x ushr mip,
                        dy = sprite.y ushr mip,
                        pad = padding ushr mip,
                        totalW = ((contents.width() + padding * 2) ushr mip).coerceAtLeast(sw),
                        totalH = ((contents.height() + padding * 2) ushr mip).coerceAtLeast(sh),
                    )
                }
                if (statics.size >= 32) statics.parallelStream().forEach(pack)
                else statics.forEach(pack)
                encoder.writeToTexture(texture, img, mip, 0, 0, 0)
            } finally {
                img.close()
            }
        }
        return true
    }

    fun uploadSpritePatch(
        encoder: CommandEncoder,
        texture: GpuTexture,
        sprite: TextureAtlasSprite,
        mips: Array<NativeImage>,
        maxMipLevel: Int,
    ) {
        val contents = sprite.contents()
        val padding = (sprite as TextureAtlasSpriteAccessor).`adm$padding`()
        val levels = maxMipLevel.coerceAtMost(mips.size - 1)
        for (mip in 0..levels) {
            val src = mips[mip]
            val pad = padding ushr mip
            val dx = sprite.x ushr mip
            val dy = sprite.y ushr mip
            val totalW = ((contents.width() + padding * 2) ushr mip).coerceAtLeast(src.width)
            val totalH = ((contents.height() + padding * 2) ushr mip).coerceAtLeast(src.height)
            if (pad == 0 && totalW == src.width && totalH == src.height) {
                encoder.writeToTexture(texture, src, mip, 0, dx, dy)
            } else {
                val patch = NativeImage(NativeImage.Format.RGBA, totalW, totalH, false)
                try {
                    blitPadded(
                        srcPtr = src.pointer,
                        srcStride = src.width.toLong() * 4L,
                        sw = src.width,
                        sh = src.height,
                        dstPtr = patch.pointer,
                        dstStride = totalW.toLong() * 4L,
                        dstW = totalW,
                        dstH = totalH,
                        dx = 0,
                        dy = 0,
                        pad = pad,
                        totalW = totalW,
                        totalH = totalH,
                    )
                    encoder.writeToTexture(texture, patch, mip, 0, dx, dy)
                } finally {
                    patch.close()
                }
            }
        }
    }

    private fun blitPadded(
        srcPtr: Long,
        srcStride: Long,
        sw: Int,
        sh: Int,
        dstPtr: Long,
        dstStride: Long,
        dstW: Int,
        dstH: Int,
        dx: Int,
        dy: Int,
        pad: Int,
        totalW: Int,
        totalH: Int,
    ) {
        if (sw <= 0 || sh <= 0 || totalW <= 0 || totalH <= 0) return
        if (dx < 0 || dy < 0 || dx + totalW > dstW || dy + totalH > dstH) return

        val copyBytes = sw.toLong() * 4L
        val leftPad = pad.coerceAtMost(totalW - sw).coerceAtLeast(0)
        val rightPad = (totalW - leftPad - sw).coerceAtLeast(0)
        val topPad = pad.coerceAtMost(totalH - sh).coerceAtLeast(0)
        val bottomPad = (totalH - topPad - sh).coerceAtLeast(0)

        if (leftPad == 0 && rightPad == 0 && topPad == 0 && bottomPad == 0) {
            for (row in 0 until sh) {
                MemoryUtil.memCopy(
                    srcPtr + row * srcStride,
                    dstPtr + (dy + row) * dstStride + dx * 4L,
                    copyBytes,
                )
            }
            return
        }

        // Interior rows with horizontal clamp-to-edge padding.
        for (row in 0 until sh) {
            val sRow = srcPtr + row * srcStride
            val dRow = dstPtr + (dy + topPad + row) * dstStride + dx * 4L
            MemoryUtil.memCopy(sRow, dRow + leftPad * 4L, copyBytes)
            if (leftPad > 0) {
                val leftPx = MemoryUtil.memGetInt(sRow)
                for (x in 0 until leftPad) MemoryUtil.memPutInt(dRow + x * 4L, leftPx)
            }
            if (rightPad > 0) {
                val rightPx = MemoryUtil.memGetInt(sRow + (sw - 1) * 4L)
                val base = dRow + (leftPad + sw) * 4L
                for (x in 0 until rightPad) MemoryUtil.memPutInt(base + x * 4L, rightPx)
            }
        }

        // Top & bottom clamp-to-edge rows (copy already-padded first/last interior row).
        val rowBytes = totalW.toLong() * 4L
        if (topPad > 0) {
            val firstRow = dstPtr + (dy + topPad) * dstStride + dx * 4L
            for (r in 0 until topPad) {
                MemoryUtil.memCopy(firstRow, dstPtr + (dy + r) * dstStride + dx * 4L, rowBytes)
            }
        }
        if (bottomPad > 0) {
            val lastRow = dstPtr + (dy + topPad + sh - 1) * dstStride + dx * 4L
            for (r in 0 until bottomPad) {
                MemoryUtil.memCopy(lastRow, dstPtr + (dy + topPad + sh + r) * dstStride + dx * 4L, rowBytes)
            }
        }
    }
}
