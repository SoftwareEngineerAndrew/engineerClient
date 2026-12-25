package io.github.aeterna.mixin;

import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import io.github.aeterna.gpu.SodiumRendererPool;
import java.util.function.Supplier;
import net.minecraft.client.renderer.MappableRingBuffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// Sodium's VK indirect draw context: its "Indirect ring buffer" (3 slots) survives renderer rebuilds (SodiumRendererPool).
// Only the context's first ring (ringBuffer == null) can come from the pool; growth recreates as Sodium does.
// Once per renderer init/delete: @WrapOperation's allocation is irrelevant here.
@Pseudo
@Mixin(targets = "net.caffeinemc.mods.sodium.client.gpu.device.context.VKIndirectContext", remap = false)
abstract class SodiumIndirectRingPoolMixin {
   @Shadow(remap = false)
   private MappableRingBuffer ringBuffer;

   @Shadow(remap = false)
   private int currentSize;

   @WrapOperation(
      method = "recreateRingBuffer(I)V",
      at = @At(value = "NEW", target = "net/minecraft/client/renderer/MappableRingBuffer"),
      remap = false
   )
   private MappableRingBuffer aeterna$reuseRing(Supplier<String> label, int usage, int size, Operation<MappableRingBuffer> original) {
      if (this.ringBuffer == null) {
         MappableRingBuffer pooled = SodiumRendererPool.acquireRing(size);
         if (pooled != null) {
            return pooled;
         }
      }
      SodiumRendererPool.noteRingCreated(size);
      return original.call(label, usage, size);
   }

   // a pooled ring may be bigger than asked: the context's capacity is the ring's real size
   @Inject(method = "recreateRingBuffer(I)V", at = @At("RETURN"), remap = false)
   private void aeterna$syncSize(int size, CallbackInfo ci) {
      if (this.ringBuffer != null) {
         this.currentSize = this.ringBuffer.size();
      }
   }

   @WrapWithCondition(
      method = "delete()V",
      at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/MappableRingBuffer;close()V"),
      remap = false
   )
   private boolean aeterna$poolRingOnDelete(MappableRingBuffer ring) {
      return !SodiumRendererPool.releaseRing(ring);
   }
}
