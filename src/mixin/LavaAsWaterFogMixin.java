package com.engineerclient.mixin;

import com.engineerclient.render.Visibility;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import net.minecraft.client.renderer.fog.FogRenderer;
import net.minecraft.world.level.material.FogType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Visibility's Lava As Water: water's fog with your head in lava. */
@Mixin(FogRenderer.class)
public class LavaAsWaterFogMixin {
    @ModifyReturnValue(method = "getFogType", at = @At("RETURN"))
    private FogType ec$lavaAsWater(FogType type) {
        return type == FogType.LAVA && Visibility.lavaAsWater() ? FogType.WATER : type;
    }
}
