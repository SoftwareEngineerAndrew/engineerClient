package io.github.aeterna.mixin;

import io.github.aeterna.gui.RetainedHudCache;
import net.minecraft.client.renderer.MappableRingBuffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.ModifyConstant;

/**
 * Expands {@link MappableRingBuffer} from 3 to 8 slots when {@link io.github.aeterna.Aeterna#retainedHud} is enabled
 * so up to 3 dirty HUD layer flushes plus the main frame draw can rotate in the same frame without stalling.
 */
@Mixin(MappableRingBuffer.class)
abstract class MappableRingBufferHudMixin {
   @ModifyConstant(method = {"<init>", "rotate", "close"}, constant = @Constant(intValue = 3))
   private int aeterna$expandRingForRetainedHud(int original) {
      return RetainedHudCache.RING_BUFFER_SLOTS;
   }
}
