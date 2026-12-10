package com.engineerclient.mixin.sodium;

import com.engineerclient.performance.ChunkBuildState;
import com.engineerclient.performance.ChunkJobSignal;
import com.engineerclient.performance.IdleLaneAccess;
import com.engineerclient.performance.ServerBlockPromotion;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import com.llamalad7.mixinextras.sugar.Local;
import java.util.Collection;
import java.util.Iterator;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.executor.ChunkJob;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

// Idle pre-mesh lane (C1-2) on ChunkJobQueue. Pre-mesh jobs go to a second deque that a worker polls only when Sodium's own
// deque is empty; they never enter jobDurationSum (Sodium's deferred budget) or size(). The queue's one semaphore counts jobs in
// both deques, so a parked worker wakes for either.
@Pseudo
@Mixin(targets = "net.caffeinemc.mods.sodium.client.render.chunk.compile.executor.ChunkJobQueue", remap = false)
public abstract class ChunkJobQueueIdleMixin implements IdleLaneAccess {
   @Shadow(remap = false) @Final private ConcurrentLinkedDeque<ChunkJob> jobs;
   @Shadow(remap = false) @Final private AtomicLong jobDurationSum;

   @Unique private final ConcurrentLinkedDeque<ChunkJob> ec$idle = new ConcurrentLinkedDeque<>();
   @Unique private final AtomicInteger ec$idleQueued = new AtomicInteger();
   @Unique private final ConcurrentLinkedDeque<ChunkJob> ec$serverBlock = new ConcurrentLinkedDeque<>();
   @Unique private final AtomicInteger ec$serverBlockQueued = new AtomicInteger();

   @WrapWithCondition(
      method = "add",
      at = @At(value = "INVOKE", target = "Ljava/util/concurrent/ConcurrentLinkedDeque;addLast(Ljava/lang/Object;)V"),
      remap = false
   )
   private boolean ec$routeIdle(ConcurrentLinkedDeque<?> deque, Object job) {
      if (ChunkBuildState.routeServerBlock) {
         ((ChunkJobSignal)job).ec$setServerBlock(true);
         this.ec$serverBlock.addLast((ChunkJob)job);
         ServerBlockPromotion.laneQueuedNow = this.ec$serverBlockQueued.incrementAndGet();
         return false;
      }
      if (!ChunkBuildState.routeIdle) {
         return true;
      }
      ((ChunkJobSignal)job).ec$setIdle(true);
      this.ec$idle.addLast((ChunkJob)job);
      this.ec$idleQueued.incrementAndGet();
      ChunkBuildState.idleRouted++;
      return false;
   }

   @ModifyArg(
      method = "add",
      at = @At(value = "INVOKE", target = "Ljava/util/concurrent/atomic/AtomicLong;addAndGet(J)J"),
      remap = false
   )
   private long ec$idleAddDuration(long delta) {
      return (ChunkBuildState.routeIdle || ChunkBuildState.routeServerBlock) ? 0L : delta;
   }

   @Inject(method = "getNextTask", at = @At("HEAD"), cancellable = true, remap = false)
   private void ec$pollServerBlockFirst(CallbackInfoReturnable<ChunkJob> cir) {
      ChunkJob sb = this.ec$serverBlock.poll();
      if (sb != null) {
         ServerBlockPromotion.laneQueuedNow = Math.max(0, this.ec$serverBlockQueued.decrementAndGet());
         cir.setReturnValue(sb);
      }
   }

   @ModifyReturnValue(method = "getNextTask", at = @At("RETURN"), remap = false)
   private ChunkJob ec$pollIdle(ChunkJob job) {
      if (job != null) {
         return job;
      }
      ChunkJob idle = this.ec$idle.poll();
      if (idle != null) {
         this.ec$idleQueued.decrementAndGet();
      }
      return idle;
   }

   @ModifyArg(
      method = "waitForNextJob",
      at = @At(value = "INVOKE", target = "Ljava/util/concurrent/atomic/AtomicLong;addAndGet(J)J"),
      remap = false
   )
   private long ec$idleTakeDuration(long delta, @Local ChunkJob job) {
      return job instanceof ChunkJobSignal s && (s.ec$isIdle() || s.ec$isServerBlock()) ? 0L : delta;
   }

   @ModifyReturnValue(method = "size", at = @At("RETURN"), remap = false)
   private int ec$sizeWithoutIdle(int size) {
      return Math.max(0, size - this.ec$idleQueued.get() - this.ec$serverBlockQueued.get());
   }

   // shutdown cancels what it returns: waiting server-block and idle jobs too
   @ModifyReturnValue(method = "shutdown", at = @At("RETURN"), remap = false)
   private Collection<ChunkJob> ec$shutdownIdle(Collection<ChunkJob> list) {
      ChunkJob j;
      while ((j = this.ec$serverBlock.poll()) != null) {
         this.ec$serverBlockQueued.decrementAndGet();
         list.add(j);
      }
      ServerBlockPromotion.laneQueuedNow = 0;
      while ((j = this.ec$idle.poll()) != null) {
         this.ec$idleQueued.decrementAndGet();
         list.add(j);
      }
      return list;
   }

   @Override
   public int ec$idleQueued() {
      return this.ec$idleQueued.get();
   }

   @Override
   public Iterator<ChunkJob> ec$idleIterator() {
      return this.ec$idle.iterator();
   }

   @Override
   public boolean ec$promote(ChunkJob job) {
      if (!this.ec$idle.remove(job)) {
         return false;
      }
      this.ec$idleQueued.decrementAndGet();
      ((ChunkJobSignal)job).ec$setIdle(false);
      // its queue permit already counts it
      this.jobDurationSum.addAndGet(job.getEstimatedDuration());
      this.jobs.addLast(job);
      return true;
   }
}
