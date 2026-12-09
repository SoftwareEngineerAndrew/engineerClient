package io.github.aeterna.mixin;

import com.engineerclient.culling.EntityCulling;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;
import io.github.aeterna.residency.BlockEntityFilter;
import java.util.List;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.extract.LevelExtractor;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.util.Util;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

// One hook per section (not per block entity): the section's block entity list is swapped for BlockEntityFilter's cached
// filtered copy at the STORE of the local, i.e. after OBE's WrapOperation on getRenderableBlockEntities() (which removes baked
// entries from the section's own list in place) has produced its result. Zero-alloc injector types only.
@Mixin(value = LevelExtractor.class, priority = 1100)
abstract class BlockEntityListFilterMixin {
   // Vanilla skips a section's block entities while its fade-in visibility is below this (ldc in extractVisibleBlockEntities,
   // pinned by CleanupWaveTest); cached skull states are appended under the same rule.
   @Unique
   private static final float VANILLA_MIN_SECTION_VISIBILITY = 0.3F;

   @Shadow @Final private ClientLevel level;

   @ModifyVariable(method = "extractVisibleBlockEntities", at = @At(value = "STORE", ordinal = 0))
   private List<BlockEntity> aeterna$filterSectionBlockEntities(
      List<BlockEntity> list,
      @Local SectionRenderDispatcher.RenderSection section,
      @Local long fadeMs,
      @Local(argsOnly = true) LevelRenderState state
   ) {
      if (list == null || list.isEmpty()) {
         return list;
      }
      boolean visible = section.getVisibility(Util.getMillis(), fadeMs) >= VANILLA_MIN_SECTION_VISIBILITY;
      return BlockEntityFilter.filter(list, this.level.destructionProgress(), state.blockEntityRenderStates, visible);
   }

   // Globally rendered block entities (beacons...) are few and their set is iterated with Iterator.remove(): keep vanilla's
   // set, drop a room-culled one's extracted state instead (no per-entity cancellable inject).
   @ModifyExpressionValue(
      method = "extractVisibleBlockEntities",
      at = @At(
         value = "INVOKE",
         target = "Lnet/minecraft/client/renderer/blockentity/BlockEntityRenderDispatcher;tryExtractRenderState(Lnet/minecraft/world/level/block/entity/BlockEntity;FLnet/minecraft/client/renderer/feature/ModelFeatureRenderer$CrumblingOverlay;Z)Lnet/minecraft/client/renderer/blockentity/state/BlockEntityRenderState;",
         ordinal = 1
      )
   )
   private BlockEntityRenderState aeterna$cullGlobalBlockEntity(BlockEntityRenderState state, @Local(ordinal = 0) BlockEntity blockEntity) {
      return state != null && EntityCulling.cullsBlockEntity(blockEntity) ? null : state;
   }
}
