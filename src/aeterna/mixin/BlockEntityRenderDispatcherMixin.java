package io.github.aeterna.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import io.github.aeterna.Aeterna;
import io.github.aeterna.ModCompat;
import io.github.aeterna.RenderStateCache;
import io.github.aeterna.residency.BlockEntityFilter;
import io.github.aeterna.residency.SkullBlockResident;
import io.github.aeterna.residency.SkullBlockResident.Mode;
import io.github.aeterna.residency.SkullRenderStateHolder;
import io.github.aeterna.residency.SkullResidentHolder;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import net.minecraft.client.renderer.blockentity.state.SkullBlockRenderState;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer.CrumblingOverlay;
import net.minecraft.world.item.component.ResolvableProfile;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.SkullBlockEntity;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

// Skull residency tagging on extraction (zero-alloc @ModifyReturnValue). What is skipped (room-culled, GPU-retained, cached
// extract state) is decided per section by BlockEntityFilter when a residency/visibility input changes, not here per block
// entity per frame; the old cancellable HEAD inject and its per-frame block state / owner profile / light checks are gone
// (block state / data / removal / destruction / animation / light are events that bump BlockEntityFilter; light: the client light
// swap reports the sections it publishes, LightSectionSwapMixin, and residents there are re-read before this frame's extraction).
@Mixin(BlockEntityRenderDispatcher.class)
abstract class BlockEntityRenderDispatcherMixin {
   @ModifyReturnValue(method = "tryExtractRenderState", at = @At("RETURN"))
   private <E extends BlockEntity> @Nullable BlockEntityRenderState aeterna$tagSkullState(
      @Nullable BlockEntityRenderState returned,
      E blockEntity,
      float partialTick,
      @Nullable CrumblingOverlay crumblingOverlay,
      boolean offScreen
   ) {
      // removed but still in the section's stale list until its rebuild lands: vanilla draws it from that list, a resident
      // would outlive the list (setRemoved already ran, nothing would release it)
      if (!Aeterna.enabled
         || blockEntity.isRemoved()
         || !(returned instanceof SkullBlockRenderState state)
         || !(blockEntity instanceof SkullBlockEntity skull)
         || !(blockEntity instanceof SkullResidentHolder holder)) {
         return returned;
      }

      if (crumblingOverlay != null || skull.getAnimation(0.0F) != 0.0F || skull.getAnimation(1.0F) != 0.0F) {
         SkullBlockResident resident = holder.aeterna$skullResident();
         if (resident != null && (resident.mode != Mode.DYNAMIC || resident.cachedExtractState != null)) {
            resident.invalidate();
         }
         return returned;
      }

      // Wait for async custom skin resolve before cache/GPU capture, else SkyBlock heads freeze as Steve/Alex.
      ResolvableProfile profile = skull.getOwnerProfile();
      if (profile != null && !Minecraft.getInstance().playerSkinRenderCache().lookup(profile).isDone()) {
         return returned;
      }

      boolean retainThisSkull = Aeterna.gpuRetained && ModCompat.shouldRetainSkullBlock(skull);
      if (!retainThisSkull) {
         if (ModCompat.isBakedByObe(skull)) {
            return returned;
         }
         SkullBlockResident resident = holder.aeterna$skullResident();
         if (resident == null) {
            resident = new SkullBlockResident(skull);
            holder.aeterna$setSkullResident(resident);
         } else if (resident.mode != Mode.DYNAMIC) {
            // retention turned off / OBE took it: drop the GPU copy, else double draw
            resident.invalidate();
         }
         boolean newlyCached = resident.cachedExtractState == null || resident.cachedExtractEpoch != RenderStateCache.currentEpoch();
         resident.cachedExtractState = state;
         resident.cachedOwnerProfile = profile;
         resident.cachedExtractEpoch = RenderStateCache.currentEpoch();
         resident.lastBlockState = skull.getBlockState();
         resident.lastLightCoords = state.lightCoords;
         BlockEntityFilter.track(resident);
         if (newlyCached) {
            BlockEntityFilter.bump(BlockEntityFilter.BUMP_TAG);
         }
         return returned;
      }

      SkullBlockResident resident = holder.aeterna$skullResident();
      if (resident == null) {
         resident = new SkullBlockResident(skull);
         holder.aeterna$setSkullResident(resident);
      }
      if (resident.mode == Mode.DYNAMIC) {
         resident.mode = Mode.SETTLING;
      }
      resident.cachedOwnerProfile = profile;
      resident.lastBlockState = skull.getBlockState();
      resident.lastLightCoords = state.lightCoords;
      BlockEntityFilter.track(resident);
      ((SkullRenderStateHolder)state).aeterna$setSkullResident(resident);
      return returned;
   }
}
