package io.github.aeterna.mixin;
import io.github.aeterna.residency.*; import net.minecraft.world.level.Level; import net.minecraft.world.level.block.entity.BlockEntity; import net.minecraft.world.level.storage.ValueInput; import org.jspecify.annotations.Nullable; import org.spongepowered.asm.mixin.*; import org.spongepowered.asm.mixin.injection.*; import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(BlockEntity.class)
abstract class BlockEntityMixin {
   @Shadow @Nullable protected Level level;

   @Inject(method = "setRemoved", at = @At("HEAD"))
   private void aeterna$onBlockRemoved(CallbackInfo ci) { this.aeterna$invalidateSkull(true); }

   @Inject(method = "loadWithComponents", at = @At("HEAD"))
   private void aeterna$onBlockLoaded(ValueInput input, CallbackInfo ci) { this.aeterna$invalidateSkull(false); }

   @Unique
   private void aeterna$invalidateSkull(boolean detach) {
      if (this instanceof SkullResidentHolder holder && this.level != null && this.level.isClientSide()) {
         SkullBlockResident r = holder.aeterna$skullResident();
         if (r != null) {
            io.github.aeterna.Diagnostics.noteInvalidation(detach ? "skullRemoved" : "skullReloaded");
            r.invalidate();
            if (detach) holder.aeterna$setSkullResident(null);
         }
      }
   }
}
