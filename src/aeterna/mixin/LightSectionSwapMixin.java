package io.github.aeterna.mixin;

import io.github.aeterna.residency.BlockEntityFilter;
import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.client.multiplayer.ClientChunkCache;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.LightChunkGetter;
import net.minecraft.world.level.lighting.LayerLightSectionStorage;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Event-driven skull light (C4-1). swapSectionMap is the only place a light storage's VISIBLE section data changes (26.3: reads go
 * through visibleSectionData; propagation, queued packet data, section status and retain changes all land in changedSections and
 * are published here, and onLightUpdate fires from here for sectionsAffectedByLightUpdates). On the client it runs in
 * ClientLevel.update, every frame before extraction. HEAD: note the sections about to be published (both sets, the integrated
 * server's storages ignored); RETURN: the data is visible, re-read residents there (BlockEntityFilter.flushLightSections).
 * Non-cancellable, runs at most twice per frame (sky + block storage), and both sets are walked only while a skull is kept.
 */
@Mixin(LayerLightSectionStorage.class)
abstract class LightSectionSwapMixin {
   @Shadow
   @Final
   protected LightChunkGetter chunkSource;

   @Shadow
   @Final
   protected LongSet changedSections;

   @Shadow
   @Final
   protected LongSet sectionsAffectedByLightUpdates;

   @Inject(method = "swapSectionMap", at = @At("HEAD"), require = 1)
   private void aeterna$noteLightSections(CallbackInfo ci) {
      if (this.chunkSource instanceof ClientChunkCache && BlockEntityFilter.wantsLightSections()) {
         this.changedSections.forEach(BlockEntityFilter.NOTE_LIGHT_SECTION);
         this.sectionsAffectedByLightUpdates.forEach(BlockEntityFilter.NOTE_LIGHT_SECTION);
      }
   }

   @Inject(method = "swapSectionMap", at = @At("RETURN"), require = 1)
   private void aeterna$flushLightSections(CallbackInfo ci) {
      if (this.chunkSource instanceof ClientChunkCache cache) {
         BlockEntityFilter.flushLightSections(cache.getLevel() instanceof Level level ? level : null);
      }
   }
}
