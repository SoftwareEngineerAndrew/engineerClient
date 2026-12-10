package com.engineerclient.mixin.sodium;

import com.engineerclient.performance.ChunkBuildState;
import com.engineerclient.performance.ChunkJobSignal;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.executor.ChunkJobCollector;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.executor.ChunkJobTyped;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.tasks.ChunkBuilderTask;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// Exact permits (C1-3) on ChunkJobTyped: the two exits that never reach the consumer (setCancelled before start, execute
// returning after a cancel) release the job's permit once. Once per job, not per frame.
@Pseudo
@Mixin(value = ChunkJobTyped.class, remap = false)
public abstract class ChunkJobSignalMixin implements ChunkJobSignal {
   @Shadow(remap = false) private volatile boolean cancelled;
   @Shadow(remap = false) private volatile boolean started;
   @Shadow(remap = false) @Final private ChunkBuilderTask<?> task;

   @Unique private boolean ec$signalled;
   @Unique private boolean ec$owedRelease;
   @Unique private volatile @Nullable ChunkJobCollector ec$collector;
   @Unique private volatile boolean ec$idle;
   @Unique private volatile boolean ec$serverBlock;

   @Override
   public synchronized boolean ec$claimSignal() {
      if (this.ec$signalled) {
         return false;
      }
      this.ec$signalled = true;
      return true;
   }

   @Override
   public synchronized boolean ec$signalled() {
      return this.ec$signalled;
   }

   @Override
   public synchronized boolean ec$takeOwedRelease() {
      boolean owed = this.ec$owedRelease;
      this.ec$owedRelease = false;
      return owed;
   }

   @Override
   public synchronized void ec$setOwedRelease() {
      this.ec$owedRelease = true;
   }

   @Override
   public void ec$setCollector(ChunkJobCollector collector) {
      this.ec$collector = collector;
   }

   @Override
   public @Nullable ChunkJobCollector ec$collector() {
      return this.ec$collector;
   }

   @Override
   public boolean ec$isIdle() {
      return this.ec$idle;
   }

   @Override
   public void ec$setIdle(boolean idle) {
      this.ec$idle = idle;
   }

   @Override
   public boolean ec$isServerBlock() {
      return this.ec$serverBlock;
   }

   @Override
   public void ec$setServerBlock(boolean serverBlock) {
      this.ec$serverBlock = serverBlock;
   }

   @Override
   public Object ec$section() {
      return this.task.getRenderSection();
   }

   @Inject(method = "setCancelled", at = @At("TAIL"), remap = false)
   private void ec$cancelled(CallbackInfo ci) {
      if (!this.started) {
         ChunkBuildState.onCancelledUnstarted(this);
      }
   }

   @Inject(method = "execute", at = @At("RETURN"), remap = false)
   private void ec$executed(CallbackInfo ci) {
      ChunkBuildState.onExecuteReturn(this, this.cancelled);
   }
}
