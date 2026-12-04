package io.github.aeterna.mixin;

import io.github.aeterna.residency.SkullBlockResident;
import io.github.aeterna.residency.SkullResidentHolder;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.storage.ValueInput;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(BlockEntity.class)
abstract class BlockEntityMixin {
   @Shadow
   @Nullable protected Level level;

   @Inject(method = "setRemoved", at = @At("HEAD"))
   private void aeterna$onBlockRemoved(CallbackInfo ci) {
      this.aeterna$invalidateSkull(true);
   }

   @Inject(method = "loadWithComponents", at = @At("HEAD"))
   private void aeterna$onBlockLoaded(ValueInput input, CallbackInfo ci) {
      this.aeterna$invalidateSkull(false);
   }

   @Unique
   private void aeterna$invalidateSkull(boolean detach) {
      if (this instanceof SkullResidentHolder holder && this.level != null && this.level.isClientSide()) {
         SkullBlockResident resident = holder.aeterna$skullResident();
         if (resident != null) {
            io.github.aeterna.Diagnostics.noteInvalidation(detach ? "skullRemoved" : "skullReloaded");
            resident.invalidate();
            if (detach) {
               holder.aeterna$setSkullResident(null);
            }
         }
      }
   }
}
