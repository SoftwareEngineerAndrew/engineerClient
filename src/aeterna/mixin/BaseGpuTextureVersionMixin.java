package io.github.aeterna.mixin;

import com.mojang.renderpearl.backend.common.BaseGpuTexture;
import io.github.aeterna.gui.GpuTextureContentVersion;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

// Common base of the Vulkan and GL texture implementations: one int per texture, no hooks of its own.
@Mixin(BaseGpuTexture.class)
abstract class BaseGpuTextureVersionMixin implements GpuTextureContentVersion {
   @Unique
   private int aeterna$contentVersion;

   @Override
   public int aeterna$contentVersion() {
      return this.aeterna$contentVersion;
   }

   @Override
   public void aeterna$bumpContentVersion() {
      this.aeterna$contentVersion++;
   }
}
