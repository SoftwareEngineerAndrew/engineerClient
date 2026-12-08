package io.github.aeterna.mixin;
import io.github.aeterna.*; import io.github.aeterna.residency.*; import io.github.aeterna.residency.SkullBlockResident.Mode; import java.util.Objects; import net.minecraft.client.Minecraft; import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher; import net.minecraft.client.renderer.blockentity.state.*; import net.minecraft.client.renderer.feature.ModelFeatureRenderer.CrumblingOverlay; import net.minecraft.util.LightCoordsUtil; import net.minecraft.world.item.component.ResolvableProfile; import net.minecraft.world.level.Level; import net.minecraft.world.level.block.entity.*; import org.jspecify.annotations.Nullable; import org.spongepowered.asm.mixin.*; import org.spongepowered.asm.mixin.injection.*; import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(BlockEntityRenderDispatcher.class)
abstract class BlockEntityRenderDispatcherMixin {
   @Unique private static boolean aeterna$skullDirty(SkullBlockEntity skull, SkullBlockResident r) {
      if (skull.getBlockState() != r.lastBlockState || !Objects.equals(skull.getOwnerProfile(), r.cachedOwnerProfile)) { r.invalidate(); return true; }
      Level level = skull.getLevel();
      if (level != null && !com.engineerclient.render.Visibility.INSTANCE.fullbright()) {
         long now = level.getGameTime();
         if (now >= r.nextLightCheckTick) {
            if (LightCoordsUtil.getLightCoords(level, skull.getBlockPos()) != r.lastLightCoords) { r.invalidate(); return true; }
            r.nextLightCheckTick = now + 10L;
         }
      }
      return false;
   }
   @Inject(method = "tryExtractRenderState", at = @At("HEAD"), cancellable = true)
   private <E extends BlockEntity> void aeterna$skipRetainedSkull(E be, float pt, @Nullable CrumblingOverlay crumble, boolean off, CallbackInfoReturnable<BlockEntityRenderState> cir) {
      if (crumble == null && com.engineerclient.culling.EntityCulling.cullsBlockEntity(be)) { cir.setReturnValue(null); return; }
      if (!Aeterna.enabled || StateVerifier.active || !(be instanceof SkullBlockEntity skull) || !(be instanceof SkullResidentHolder holder)) return;
      SkullBlockResident r = holder.aeterna$skullResident();
      if (r == null) return;
      if (crumble != null || skull.getAnimation(0.0F) != 0.0F || skull.getAnimation(1.0F) != 0.0F) { r.invalidate(); return; }
      if (!Aeterna.gpuRetained || !ModCompat.shouldRetainSkullBlock(skull)) {
         if (r.mode != Mode.DYNAMIC) r.invalidate();
         if (!ModCompat.isBakedByObe(skull) && r.cachedExtractState != null && r.cachedExtractEpoch == RenderStateCache.currentEpoch() && !aeterna$skullDirty(skull, r)) cir.setReturnValue(r.cachedExtractState);
         return;
      }
      if (r.mode == Mode.RETAINED_GPU && r.cell != null && r.cell.hasUploadedGpu() && r.uploadedBuildId() == r.cell.buildId && !aeterna$skullDirty(skull, r)) cir.setReturnValue(null);
   }
   @Inject(method = "tryExtractRenderState", at = @At("RETURN"))
   private <E extends BlockEntity> void aeterna$tagSkullState(E be, float pt, @Nullable CrumblingOverlay crumble, boolean off, CallbackInfoReturnable<BlockEntityRenderState> cir) {
      if (!Aeterna.enabled || !(cir.getReturnValue() instanceof SkullBlockRenderState state) || !(be instanceof SkullBlockEntity skull) || !(be instanceof SkullResidentHolder holder)) return;
      if (crumble != null || skull.getAnimation(0.0F) != 0.0F || skull.getAnimation(1.0F) != 0.0F) return;
      ResolvableProfile profile = skull.getOwnerProfile();
      if (profile != null && !Minecraft.getInstance().playerSkinRenderCache().lookup(profile).isDone()) return;
      boolean retain = Aeterna.gpuRetained && ModCompat.shouldRetainSkullBlock(skull);
      if (!retain && ModCompat.isBakedByObe(skull)) return;
      SkullBlockResident r = holder.aeterna$skullResident();
      if (r == null) { r = new SkullBlockResident(skull); holder.aeterna$setSkullResident(r); }
      r.cachedOwnerProfile = profile; r.lastBlockState = skull.getBlockState(); r.lastLightCoords = state.lightCoords;
      Level level = skull.getLevel(); r.nextLightCheckTick = level != null ? level.getGameTime() + 10L : 10L;
      if (!retain) { r.cachedExtractState = state; r.cachedExtractEpoch = RenderStateCache.currentEpoch(); }
      else { if (r.mode == Mode.DYNAMIC) r.mode = Mode.SETTLING; ((SkullRenderStateHolder)state).aeterna$setSkullResident(r); }
   }
}
