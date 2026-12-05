package io.github.aeterna.mixin;

import io.github.aeterna.gui.RetainedHudCache;
import net.minecraft.client.renderer.MappableRingBuffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.ModifyConstant;

// 8 slots instead of 3 with retained HUD, so dirty layer flushes and the frame draw can rotate in one frame without stalling.
@Mixin(MappableRingBuffer.class)
abstract class MappableRingBufferHudMixin {
   @ModifyConstant(method = {"<init>", "rotate", "close"}, constant = @Constant(intValue = 3))
   private int aeterna$expandRingForRetainedHud(int original) {
      return RetainedHudCache.RING_BUFFER_SLOTS;
   }
}
