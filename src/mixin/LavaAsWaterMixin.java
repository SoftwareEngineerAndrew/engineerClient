package com.engineerclient.mixin;

import com.engineerclient.render.Visibility;
import net.minecraft.client.renderer.block.FluidStateModelSet;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/** Visibility's Lava As Water: lava gets water's model (textures, tint and layer). Vanilla's and Sodium's fluid renderers both ask here. */
@Mixin(FluidStateModelSet.class)
public class LavaAsWaterMixin {
    @ModifyVariable(method = "get", at = @At("HEAD"), argsOnly = true)
    private FluidState ec$lavaAsWater(FluidState state) {
        if (!Visibility.lavaAsWater() || !state.is(FluidTags.LAVA)) return state;
        return state.isSource() ? Fluids.WATER.getSource(false) : Fluids.FLOWING_WATER.getFlowing(state.getAmount(), false);
    }
}
