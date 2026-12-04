package io.github.aeterna.mixin;

import net.minecraft.world.entity.Display;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(Display.class)
public interface DisplayAccessor {
   @Accessor("updateRenderState")
   boolean aeterna$updatePending();
}
