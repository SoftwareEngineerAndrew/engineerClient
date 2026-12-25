package io.github.aeterna.mixin;

import net.minecraft.world.entity.EntityDimensions;
import net.minecraft.world.entity.decoration.ArmorStand;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

// Vanilla's small (baby) armor stand size; marker stands report MARKER_DIMENSIONS (0x0), so LOS uses the non-marker size.
@Mixin(ArmorStand.class)
public interface ArmorStandDimensionsAccessor {
   @Accessor("BABY_DIMENSIONS")
   static EntityDimensions aeterna$babyDimensions() {
      throw new AssertionError();
   }
}
