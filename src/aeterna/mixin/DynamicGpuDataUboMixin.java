package io.github.aeterna.mixin;

import net.minecraft.client.renderer.DynamicGpuData;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

/**
 * Pre-sizes the Dynamic Transforms UBO above vanilla's initial capacity of 2 so joining
 * worlds with entities/retained batches does not stall across 7 consecutive buffer resizes.
 */
@Mixin(DynamicGpuData.class)
abstract class DynamicGpuDataUboMixin {
   @ModifyArg(
      method = "<init>",
      at = @At(
         value = "INVOKE",
         target = "Lnet/minecraft/client/renderer/DynamicGpuDataStorageMapped;<init>(Ljava/lang/String;III)V",
         ordinal = 0
      ),
      index = 3
   )
   private int aeterna$initialTransformsCapacity(int initialCapacity) {
      return Math.max(initialCapacity, 256);
   }
}
