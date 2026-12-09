package io.github.aeterna.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.device.GpuDevice;
import io.github.aeterna.Aeterna;
import io.github.aeterna.gpu.StagedBufferWarmPool;
import java.util.List;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

// Drain recycled buffers into StagedBufferWarmPool (peak-demand retention: the pool keeps the session's recorded
// high-water mark per size class; legacy A/B mode: 10s wall-clock TTL bounded by 16 buffers / 16 MiB) so Polydium's
// 60-frame eviction (~15-30ms at 2000-3800 FPS) cannot destroy warm buffers and churn VMA allocations.
// HUD layer captures use their own GuiRenderer (RetainedHudCache), so every endFrame here is a real one: used buffers
// are fenced and recycled normally (vanilla), never held across mid-frame flushes of a shared renderer.
@Mixin(targets = "net.minecraft.client.renderer.StagedVertexBuffer$GpuBufferPool", priority = 1100)
abstract class GpuBufferPoolHudMixin {
   @Shadow
   @Final
   private List<GpuBuffer> available;

   @Unique
   private final StagedBufferWarmPool aeterna$warmPool = new StagedBufferWarmPool();

   @ModifyExpressionValue(method = "endFrame", at = @At(value = "INVOKE", target = "Ljava/util/List;isEmpty()Z", ordinal = 1))
   private boolean aeterna$skipVanillaAvailableClear(boolean original) {
      return original || Aeterna.enabled;
   }

   @Inject(method = "takeBestAvailable(II)Lcom/mojang/renderpearl/api/buffers/GpuBuffer;", at = @At("HEAD"), cancellable = true)
   private void aeterna$takeFromWarmPool(int minSize, int maxSize, CallbackInfoReturnable<GpuBuffer> cir) {
      if (!Aeterna.enabled) {
         return;
      }
      GpuBuffer warm = this.aeterna$warmPool.acquireBestFit(minSize, maxSize);
      if (warm != null) {
         cir.setReturnValue(warm);
      }
   }

   @Inject(method = "endFrame", at = @At("HEAD"))
   private void aeterna$absorbAvailableBeforeHold(GpuDevice device, CallbackInfo ci) {
      if (Aeterna.enabled && !this.available.isEmpty()) {
         this.aeterna$warmPool.absorbAvailable(this.available, System.nanoTime());
      }
   }

   @Inject(method = "tryRecycleBuffers", at = @At("RETURN"))
   private void aeterna$absorbRecycledBuffers(CallbackInfo ci) {
      if (Aeterna.enabled && !this.available.isEmpty()) {
         this.aeterna$warmPool.absorbAvailable(this.available, System.nanoTime());
      }
   }

   @Inject(method = "endFrame", at = @At("RETURN"))
   private void aeterna$absorbAndExpireWarmPool(GpuDevice device, CallbackInfo ci) {
      long now = System.nanoTime();
      if (Aeterna.enabled && !this.available.isEmpty()) {
         this.aeterna$warmPool.absorbAvailable(this.available, now);
      }
      if (!Aeterna.enabled) {
         this.aeterna$warmPool.closeAll();
      } else {
         this.aeterna$warmPool.evictExpired(now);
      }
   }

   @Inject(method = "close", at = @At("HEAD"))
   private void aeterna$closeWarmPool(CallbackInfo ci) {
      this.aeterna$warmPool.closeAll();
   }
}
