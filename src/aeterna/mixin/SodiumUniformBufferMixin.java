package io.github.aeterna.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.device.GpuDevice;
import io.github.aeterna.gpu.SodiumUniformPool;
import java.util.function.Supplier;
import net.minecraft.client.renderer.DynamicGpuDataStorage;
import net.minecraft.client.renderer.DynamicGpuDataStorageMapped;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

// Reuses Sodium's UniformBufferManager GPU buffers (sectionTimeInfo + 3-slot terrain uniform ring) across world swaps.
@Pseudo
@Mixin(targets = "net.caffeinemc.mods.sodium.client.render.chunk.UniformBufferManager", remap = false)
abstract class SodiumUniformBufferMixin {
   @Unique
   private String aeterna$uniformName;

   @Unique
   private int aeterna$uniformAlign;

   @Unique
   private int aeterna$uniformSize;

   @Unique
   private int aeterna$uniformCap;

   @WrapOperation(
      method = "<init>(Lnet/minecraft/client/multiplayer/ClientLevel;I)V",
      at = @At(
         value = "INVOKE",
         target = "Lcom/mojang/renderpearl/api/device/GpuDevice;createBuffer(Ljava/util/function/Supplier;IJ)Lcom/mojang/renderpearl/api/buffers/GpuBuffer;"
      ),
      remap = false
   )
   private GpuBuffer aeterna$reuseSectionTimeBuffer(
      GpuDevice device, Supplier<String> label, int usage, long size, Operation<GpuBuffer> original
   ) {
      GpuBuffer pooled = SodiumUniformPool.tryAcquireSectionTime(usage, size);
      if (pooled != null) {
         return pooled;
      }
      return original.call(device, label, usage, size);
   }

   @WrapOperation(
      method = "<init>(Lnet/minecraft/client/multiplayer/ClientLevel;I)V",
      at = @At(
         value = "NEW",
         target = "net/minecraft/client/renderer/DynamicGpuDataStorageMapped"
      ),
      remap = false
   )
   private DynamicGpuDataStorageMapped<?> aeterna$reuseTerrainUniformRing(
      String name, int alignment, int elementSize, int initialCapacity,
      Operation<DynamicGpuDataStorageMapped<?>> original
   ) {
      this.aeterna$uniformName = name;
      this.aeterna$uniformAlign = alignment;
      this.aeterna$uniformSize = elementSize;
      this.aeterna$uniformCap = initialCapacity;
      DynamicGpuDataStorageMapped<?> pooled = SodiumUniformPool.tryAcquireUniformStorage(name, alignment, elementSize, initialCapacity);
      if (pooled != null) {
         return pooled;
      }
      return original.call(name, alignment, elementSize, initialCapacity);
   }

   @WrapOperation(
      method = "delete()V",
      at = @At(
         value = "INVOKE",
         target = "Lcom/mojang/renderpearl/api/buffers/GpuBuffer;close()V"
      ),
      remap = false
   )
   private void aeterna$poolSectionTimeOnDelete(GpuBuffer buffer, Operation<Void> original) {
      if (!SodiumUniformPool.tryReleaseSectionTime(buffer)) {
         original.call(buffer);
      }
   }

   @WrapOperation(
      method = "delete()V",
      at = @At(
         value = "INVOKE",
         target = "Lnet/minecraft/client/renderer/DynamicGpuDataStorage;close()V"
      ),
      remap = false
   )
   private void aeterna$poolTerrainUniformRingOnDelete(DynamicGpuDataStorage<?> storage, Operation<Void> original) {
      if (storage instanceof DynamicGpuDataStorageMapped<?> mapped
         && this.aeterna$uniformName != null
         && SodiumUniformPool.tryReleaseUniformStorage(
            mapped, this.aeterna$uniformName, this.aeterna$uniformAlign, this.aeterna$uniformSize, this.aeterna$uniformCap
         )) {
         return;
      }
      original.call(storage);
   }
}
