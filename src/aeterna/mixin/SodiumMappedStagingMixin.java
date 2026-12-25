package io.github.aeterna.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.device.GpuDevice;
import io.github.aeterna.gpu.SodiumStagingPool;
import java.util.function.Supplier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

// Reuses Sodium's 32 MB MappedStagingBuffer GPU allocation across level reloads instead of freeing & calling vmaCreateBuffer every warp.
@Pseudo
@Mixin(targets = "net.caffeinemc.mods.sodium.client.gpu.arena.staging.MappedStagingBuffer", remap = false)
abstract class SodiumMappedStagingMixin {
   @WrapOperation(
      method = "<init>(I)V",
      at = @At(
         value = "INVOKE",
         target = "Lcom/mojang/renderpearl/api/device/GpuDevice;createBuffer(Ljava/util/function/Supplier;IJ)Lcom/mojang/renderpearl/api/buffers/GpuBuffer;"
      ),
      remap = false
   )
   private GpuBuffer aeterna$reuseSodiumStagingBuffer(
      GpuDevice device, Supplier<String> label, int usage, long size, Operation<GpuBuffer> original
   ) {
      GpuBuffer pooled = SodiumStagingPool.tryAcquire(size);
      if (pooled != null) {
         return pooled;
      }
      return original.call(device, label, usage, size);
   }
}
