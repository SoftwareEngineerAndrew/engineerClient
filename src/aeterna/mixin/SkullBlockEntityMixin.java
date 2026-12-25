package io.github.aeterna.mixin;

import io.github.aeterna.residency.SkullBlockResident;
import io.github.aeterna.residency.SkullResidentHolder;
import net.minecraft.world.level.block.entity.SkullBlockEntity;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

@Mixin(SkullBlockEntity.class)
abstract class SkullBlockEntityMixin implements SkullResidentHolder {
   // Dragon/piglin head ticker: an animating skull can't use a cached state or GPU copy (replaces the per-frame getAnimation check).
   @org.spongepowered.asm.mixin.injection.Inject(method = "animation", at = @org.spongepowered.asm.mixin.injection.At("RETURN"))
   private static void aeterna$onAnimationTick(net.minecraft.world.level.Level level, net.minecraft.core.BlockPos pos,
                                               net.minecraft.world.level.block.state.BlockState state, SkullBlockEntity skull,
                                               org.spongepowered.asm.mixin.injection.callback.CallbackInfo ci) {
      SkullBlockResident r = ((SkullResidentHolder)skull).aeterna$skullResident();
      if (r != null && (r.mode != SkullBlockResident.Mode.DYNAMIC || r.cachedExtractState != null) && skull.getAnimation(0.0F) != 0.0F) {
         r.invalidate();
         io.github.aeterna.residency.BlockEntityFilter.bump(io.github.aeterna.residency.BlockEntityFilter.BUMP_ANIMATION);
      }
   }

   @Unique
   private @Nullable SkullBlockResident aeterna$skullResident;

   @Override
   public @Nullable SkullBlockResident aeterna$skullResident() {
      return this.aeterna$skullResident;
   }

   @Override
   public void aeterna$setSkullResident(@Nullable SkullBlockResident resident) {
      this.aeterna$skullResident = resident;
   }
}
