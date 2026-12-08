package io.github.aeterna.mixin;
import io.github.aeterna.residency.*; import net.minecraft.world.level.block.entity.SkullBlockEntity; import org.jspecify.annotations.Nullable; import org.spongepowered.asm.mixin.*;

@Mixin(SkullBlockEntity.class)
abstract class SkullBlockEntityMixin implements SkullResidentHolder {
   @Unique private @Nullable SkullBlockResident aeterna$skullResident;
   @Override public @Nullable SkullBlockResident aeterna$skullResident() { return this.aeterna$skullResident; }
   @Override public void aeterna$setSkullResident(@Nullable SkullBlockResident r) { this.aeterna$skullResident = r; }
}
