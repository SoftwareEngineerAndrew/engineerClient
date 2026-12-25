package io.github.aeterna.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import io.github.aeterna.gpu.SodiumStagingPool;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

// Pools Sodium's unmapped staging GpuBuffer when MappedStagingBuffer.delete() finishes waiting on fences.
@Pseudo
@Mixin(targets = "net.caffeinemc.mods.sodium.client.gpu.arena.staging.MappedStagingBuffer$MappedBuffer", remap = false)
abstract class SodiumMappedBufferDeleteMixin {
   @WrapOperation(
      method = "delete()V",
      at = @At(value = "INVOKE", target = "Lcom/mojang/renderpearl/api/buffers/GpuBuffer;close()V"),
      remap = false
   )
   private void aeterna$poolSodiumStagingBuffer(GpuBuffer buffer, Operation<Void> original) {
      if (!SodiumStagingPool.tryRelease(buffer)) {
         original.call(buffer);
      }
   }
}
