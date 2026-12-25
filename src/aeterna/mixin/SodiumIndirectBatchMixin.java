package io.github.aeterna.mixin;

import io.github.aeterna.terrain.TerrainIndirectBatch;
import net.caffeinemc.mods.sodium.client.gpu.device.batch.VKIndirectDrawBatch;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

// Terrain MDI direct encoding (audit P1, TerrainMdiRenderer): Sodium's VK_INDIRECT batch exposes where its prepare() copied the commands
// into Sodium's indirect ring, plus three plain fields for the firstInstance stamp and the prepare epoch. No injection: fields and
// getters only, zero cost to Sodium's own code.
@Pseudo
@Mixin(value = VKIndirectDrawBatch.class, remap = false)
abstract class SodiumIndirectBatchMixin implements TerrainIndirectBatch {
   @Shadow(remap = false)
   private long offset;

   @Unique
   private int aeterna$stamp;

   @Unique
   private int aeterna$stampedCount;

   @Unique
   private long aeterna$preparedEpoch = -1L;

   // aeterna$commands (TerrainIndirectBatch) is SodiumBatchCommandsAccessor's generated pCommands getter on this same class: a second
   // body here was a duplicate Mixin skipped at load ("Method overwrite conflict ... Skipping method", friend's 1210 log)

   @Override
   public long aeterna$ringOffset() {
      return this.offset;
   }

   @Override
   public int aeterna$stamp() {
      return this.aeterna$stamp;
   }

   @Override
   public int aeterna$stampedCount() {
      return this.aeterna$stampedCount;
   }

   @Override
   public void aeterna$setStamp(int stamp, int stampedCount) {
      this.aeterna$stamp = stamp;
      this.aeterna$stampedCount = stampedCount;
   }

   @Override
   public long aeterna$preparedEpoch() {
      return this.aeterna$preparedEpoch;
   }

   @Override
   public void aeterna$setPreparedEpoch(long epoch) {
      this.aeterna$preparedEpoch = epoch;
   }
}
