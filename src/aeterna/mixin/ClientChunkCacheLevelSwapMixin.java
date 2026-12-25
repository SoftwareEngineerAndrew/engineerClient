package io.github.aeterna.mixin;

import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import io.github.aeterna.LevelSwapCoalescer;
import net.minecraft.client.multiplayer.ClientChunkCache;
import net.minecraft.client.renderer.extract.LevelExtractor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(ClientChunkCache.class)
abstract class ClientChunkCacheLevelSwapMixin {
   @WrapWithCondition(method = "onLightUpdate", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/extract/LevelExtractor;setSectionDirty(III)V"))
   private boolean aeterna$swapLightDirty(LevelExtractor extractor, int x, int y, int z) {
      return LevelSwapCoalescer.keepDirty();
   }
}
