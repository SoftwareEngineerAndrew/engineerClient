package io.github.aeterna.mixin;

import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.device.GpuDevice;
import io.github.aeterna.gpu.SodiumRendererPool;
import java.util.function.Supplier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

// Sodium's ArenaAggregator: new arena buffers come from SodiumRendererPool first (Sodium's own reuse size rule); its free
// list is pooled instead of closed when the renderer is deleted (inside RenderRegionManager.delete, SodiumArenaTeardownMixin).
// createBuffer/delete run per arena allocation / per renderer: @WrapOperation's allocation is irrelevant there.
@Pseudo
@Mixin(targets = "net.caffeinemc.mods.sodium.client.gpu.arena.ArenaAggregator", remap = false)
abstract class SodiumArenaPoolMixin {
   @WrapOperation(
      method = "getBufferOfSizeAtLeast(J)Lcom/mojang/renderpearl/api/buffers/GpuBuffer;",
      at = @At(
         value = "INVOKE",
         target = "Lcom/mojang/renderpearl/api/device/GpuDevice;createBuffer(Ljava/util/function/Supplier;IJ)Lcom/mojang/renderpearl/api/buffers/GpuBuffer;"
      ),
      remap = false
   )
   private GpuBuffer aeterna$reuseArena(GpuDevice device, Supplier<String> label, int usage, long size, Operation<GpuBuffer> original) {
      GpuBuffer pooled = SodiumRendererPool.acquireArena(usage, size);
      if (pooled != null) {
         return pooled;
      }
      SodiumRendererPool.noteArenaCreated(size);
      return original.call(device, label, usage, size);
   }

   @WrapWithCondition(
      method = "delete()V",
      at = @At(value = "INVOKE", target = "Lcom/mojang/renderpearl/api/buffers/GpuBuffer;close()V"),
      remap = false
   )
   private boolean aeterna$poolFreeBufferOnDelete(GpuBuffer buffer) {
      return !SodiumRendererPool.releaseArena(buffer);
   }
}
