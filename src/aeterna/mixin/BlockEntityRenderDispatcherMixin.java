package io.github.aeterna.mixin;

import io.github.aeterna.Aeterna;
import io.github.aeterna.ModCompat;
import io.github.aeterna.RenderStateCache;
import io.github.aeterna.StateVerifier;
import io.github.aeterna.residency.SkullBlockResident;
import io.github.aeterna.residency.SkullBlockResident.Mode;
import io.github.aeterna.residency.SkullRenderStateHolder;
import io.github.aeterna.residency.SkullResidentHolder;
import java.util.Objects;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import net.minecraft.client.renderer.blockentity.state.SkullBlockRenderState;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer.CrumblingOverlay;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.item.component.ResolvableProfile;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.SkullBlockEntity;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(BlockEntityRenderDispatcher.class)
abstract class BlockEntityRenderDispatcherMixin {
   @Inject(method = "tryExtractRenderState", at = @At("HEAD"), cancellable = true)
   private <E extends BlockEntity> void aeterna$skipRetainedSkull(
      E blockEntity,
      float partialTick,
      @Nullable CrumblingOverlay crumblingOverlay,
      boolean offScreen,
      CallbackInfoReturnable<BlockEntityRenderState> cir
   ) {
      if (crumblingOverlay == null && com.engineerclient.culling.EntityCulling.cullsBlockEntity(blockEntity)) {
         cir.setReturnValue(null);
         return;
      }
      if (!Aeterna.enabled
         || StateVerifier.active
         || !(blockEntity instanceof SkullBlockEntity skull)
         || !(blockEntity instanceof SkullResidentHolder holder)) {
         return;
      }

      boolean retainThisSkull = Aeterna.gpuRetained && ModCompat.shouldRetainSkullBlock(skull);
      SkullBlockResident resident = holder.aeterna$skullResident();
      if (resident == null) {
         return;
      }

      if (crumblingOverlay != null || skull.getAnimation(0.0F) != 0.0F || skull.getAnimation(1.0F) != 0.0F) {
         resident.invalidate();
         return;
      }

      if (!retainThisSkull) {
         // Unregister GPU-retained skull if OBE promotes it to baked TERRAIN or retention off, else double-draw.
         if (resident.mode != Mode.DYNAMIC) {
            resident.invalidate();
         }
         if (ModCompat.isBakedByObe(skull)) {
            return;
         }
         // Extract-cache fallback: GPU skull retention off or BBE owns rendering.
         if (resident.cachedExtractState != null && resident.cachedExtractEpoch == RenderStateCache.currentEpoch()) {
            if (skull.getBlockState() != resident.lastBlockState
               || !Objects.equals(skull.getOwnerProfile(), resident.cachedOwnerProfile)) {
               resident.invalidate();
               return;
            }
            Level level = skull.getLevel();
            if (level != null && !com.engineerclient.render.Visibility.INSTANCE.fullbright()) {
               long now = level.getGameTime();
               if (now >= resident.nextLightCheckTick) {
                  int light = LightCoordsUtil.getLightCoords(level, skull.getBlockPos());
                  if (light != resident.lastLightCoords) {
                     resident.invalidate();
                     return;
                  }
                  resident.nextLightCheckTick = now + io.github.aeterna.Tunables.skullLightRecheck;
               }
            }
            cir.setReturnValue(resident.cachedExtractState);
         }
         return;
      }

      if (resident.mode == Mode.RETAINED_GPU
         && resident.cell != null
         && resident.cell.hasUploadedGpu()
         && resident.uploadedBuildId() == resident.cell.buildId) {
         if (skull.getBlockState() != resident.lastBlockState
            || !Objects.equals(skull.getOwnerProfile(), resident.cachedOwnerProfile)) {
            resident.invalidate();
            return;
         }
         Level level = skull.getLevel();
         if (level != null && !com.engineerclient.render.Visibility.INSTANCE.fullbright()) {
            long now = level.getGameTime();
            if (now >= resident.nextLightCheckTick) {
               int light = LightCoordsUtil.getLightCoords(level, skull.getBlockPos());
               if (light != resident.lastLightCoords) {
                  resident.invalidate();
                  return;
               }
               resident.nextLightCheckTick = now + io.github.aeterna.Tunables.skullLightRecheck;
            }
         }
         cir.setReturnValue(null);
      }
   }

   @Inject(method = "tryExtractRenderState", at = @At("RETURN"))
   private <E extends BlockEntity> void aeterna$tagSkullState(
      E blockEntity,
      float partialTick,
      @Nullable CrumblingOverlay crumblingOverlay,
      boolean offScreen,
      CallbackInfoReturnable<BlockEntityRenderState> cir
   ) {
      if (!Aeterna.enabled
         || !(cir.getReturnValue() instanceof SkullBlockRenderState state)
         || !(blockEntity instanceof SkullBlockEntity skull)
         || !(blockEntity instanceof SkullResidentHolder holder)) {
         return;
      }

      if (crumblingOverlay != null || skull.getAnimation(0.0F) != 0.0F || skull.getAnimation(1.0F) != 0.0F) {
         return;
      }

      // Wait for async custom skin resolve before cache/GPU capture, else SkyBlock heads freeze as Steve/Alex.
      ResolvableProfile profile = skull.getOwnerProfile();
      if (profile != null && !Minecraft.getInstance().playerSkinRenderCache().lookup(profile).isDone()) {
         return;
      }

      boolean retainThisSkull = Aeterna.gpuRetained && ModCompat.shouldRetainSkullBlock(skull);
      if (!retainThisSkull) {
         if (ModCompat.isBakedByObe(skull)) {
            return;
         }
         SkullBlockResident resident = holder.aeterna$skullResident();
         if (resident == null) {
            resident = new SkullBlockResident(skull);
            holder.aeterna$setSkullResident(resident);
         }
         resident.cachedExtractState = state;
         resident.cachedOwnerProfile = profile;
         resident.cachedExtractEpoch = RenderStateCache.currentEpoch();
         resident.lastBlockState = skull.getBlockState();
         resident.lastLightCoords = state.lightCoords;
         Level level = skull.getLevel();
         resident.nextLightCheckTick = (level != null ? level.getGameTime() : 0L) + io.github.aeterna.Tunables.skullLightRecheck;
         return;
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
      Level level = skull.getLevel();
      resident.nextLightCheckTick = (level != null ? level.getGameTime() : 0L) + io.github.aeterna.Tunables.skullLightRecheck;
      ((SkullRenderStateHolder)state).aeterna$setSkullResident(resident);
   }
}
