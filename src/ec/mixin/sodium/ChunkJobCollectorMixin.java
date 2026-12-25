package com.engineerclient.mixin.sodium;

import com.engineerclient.performance.ChunkBuildState;
import com.engineerclient.performance.ChunkJobCollectorAccess;
import com.engineerclient.performance.ChunkJobSignal;
import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import com.llamalad7.mixinextras.sugar.Local;
import java.util.List;
import java.util.concurrent.Semaphore;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.executor.ChunkJob;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.executor.ChunkJobCollector;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.executor.ChunkJobResult;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// ChunkJobCollector: its jobs + semaphore, and the consumer side of exact permits (C1-3): a job is bound to its collector when
// submitted; the consumer releases only if the job's one-shot exit token was still free. Per job, not per frame.
@Pseudo
@Mixin(value = ChunkJobCollector.class, remap = false)
public abstract class ChunkJobCollectorMixin implements ChunkJobCollectorAccess {
   @Shadow(remap = false) @Final private Semaphore semaphore;
   @Shadow(remap = false) @Final private List<ChunkJob> submitted;

   @Unique private volatile long ec$lastWorkerSignalNs;

   @Override
   public List<ChunkJob> ec$submitted() {
      return this.submitted;
   }

   @Override
   public Semaphore ec$semaphore() {
      return this.semaphore;
   }

   @Override
   public long ec$lastWorkerSignalNs() {
      return this.ec$lastWorkerSignalNs;
   }

   @Override
   public void ec$noteWorkerSignal(long nanos) {
      // several workers can finish at once: keep the latest (racy max is fine for a timing estimate)
      if (nanos > this.ec$lastWorkerSignalNs) {
         this.ec$lastWorkerSignalNs = nanos;
      }
   }

   @ModifyArg(
      method = "addSubmittedJob",
      at = @At(value = "INVOKE", target = "Ljava/util/List;add(Ljava/lang/Object;)Z"),
      remap = false
   )
   private Object ec$bindJob(Object job) {
      if (job instanceof ChunkJobSignal s) {
         s.ec$setCollector((ChunkJobCollector)(Object)this);
      }
      return job;
   }

   // Sodium releases the permit BEFORE handing the result to buildResults: a waiter could wake and process results while the
   // last one is not in the deque yet (it then shows a frame later). With exact permits the consumer's release moves after the
   // delivery (TAIL below), so a finished wait always sees every result of its set.
   @WrapWithCondition(
      method = "onJobFinished",
      at = @At(value = "INVOKE", target = "Ljava/util/concurrent/Semaphore;release(I)V"),
      remap = false
   )
   private boolean ec$consumerRelease(Semaphore sem, int permits, @Local(argsOnly = true) ChunkJobResult<?> result) {
      ChunkJob job = ((ChunkJobResultAccessor)result).ec$associatedJob();
      if (!(job instanceof ChunkJobSignal s)) {
         return true;
      }
      if (ChunkBuildState.claimOnResult(s)) {
         s.ec$setOwedRelease();
      }
      return false;
   }

   @Inject(method = "onJobFinished", at = @At("TAIL"), remap = false)
   private void ec$releaseAfterDelivery(ChunkJobResult<?> result, CallbackInfo ci) {
      ChunkJob job = ((ChunkJobResultAccessor)result).ec$associatedJob();
      if (job instanceof ChunkJobSignal s && s.ec$takeOwedRelease()) {
         this.semaphore.release(1);
         if (!ChunkBuildState.onRenderThread()) {
            this.ec$noteWorkerSignal(System.nanoTime());
         }
      }
   }
}
