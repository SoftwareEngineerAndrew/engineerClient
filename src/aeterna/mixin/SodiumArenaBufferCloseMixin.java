package io.github.aeterna.mixin;

import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import io.github.aeterna.gpu.SodiumRendererPool;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

// A shared/dedicated arena's buffer closed during renderer teardown is pooled (SodiumRendererPool); outside teardown
// (Sodium freeing an emptied arena) it closes as before. Zero-alloc @WrapWithCondition.
@Pseudo
@Mixin(targets = "net.caffeinemc.mods.sodium.client.gpu.arena.BufferArena", remap = false)
abstract class SodiumArenaBufferCloseMixin {
   @WrapWithCondition(
      method = "close()V",
      at = @At(value = "INVOKE", target = "Lcom/mojang/renderpearl/api/buffers/GpuBuffer;close()V"),
      remap = false
   )
   private boolean aeterna$poolArenaOnTeardown(GpuBuffer buffer) {
      return !SodiumRendererPool.inTeardown() || !SodiumRendererPool.releaseArena(buffer);
   }
}
