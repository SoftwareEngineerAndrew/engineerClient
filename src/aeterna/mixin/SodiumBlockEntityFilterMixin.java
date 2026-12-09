package io.github.aeterna.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;
import io.github.aeterna.residency.BlockEntityFilter;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import java.util.SortedSet;
import net.caffeinemc.mods.sodium.client.render.SodiumWorldRenderer;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.server.level.BlockDestructionProgress;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

// Sodium path of BlockEntityFilter: each section's block entity array (culled and global) is swapped for the cached filtered
// copy once per section per frame. OBE's per-entity cancel in extractBlockEntity HEAD still applies to what we keep.
@Pseudo
@Mixin(value = SodiumWorldRenderer.class, remap = false)
abstract class SodiumBlockEntityFilterMixin {
   @ModifyExpressionValue(
      method = "extractBlockEntities",
      at = @At(
         value = "INVOKE",
         target = "Lnet/caffeinemc/mods/sodium/client/render/chunk/region/RenderRegion;getCulledBlockEntities(I)[Lnet/minecraft/world/level/block/entity/BlockEntity;"
      ),
      remap = false
   )
   private BlockEntity[] aeterna$filterCulled(
      BlockEntity[] array,
      @Local(argsOnly = true) Long2ObjectMap<SortedSet<BlockDestructionProgress>> destruction,
      @Local(argsOnly = true) LevelRenderState state
   ) {
      return BlockEntityFilter.filter(array, destruction, state.blockEntityRenderStates);
   }

   @ModifyExpressionValue(
      method = "extractBlockEntities",
      at = @At(
         value = "INVOKE",
         target = "Lnet/caffeinemc/mods/sodium/client/render/chunk/region/RenderRegion;getGlobalBlockEntities(I)[Lnet/minecraft/world/level/block/entity/BlockEntity;"
      ),
      remap = false
   )
   private BlockEntity[] aeterna$filterGlobal(
      BlockEntity[] array,
      @Local(argsOnly = true) Long2ObjectMap<SortedSet<BlockDestructionProgress>> destruction,
      @Local(argsOnly = true) LevelRenderState state
   ) {
      return BlockEntityFilter.filter(array, destruction, state.blockEntityRenderStates);
   }
}
