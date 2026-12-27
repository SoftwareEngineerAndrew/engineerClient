package com.engineerclient.mixin;

import com.engineerclient.render.Visibility;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import net.minecraft.client.renderer.fog.FogRenderer;
import net.minecraft.world.level.material.FogType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

// Visibility Lava As Water: water fog w/ head in lava.
@Mixin(FogRenderer.class)
public class LavaAsWaterFogMixin {
    @ModifyReturnValue(method = "getFogType", at = @At("RETURN"))
    private FogType ec$lavaAsWater(FogType type) {
        if (type != FogType.LAVA) return type;
        if (Visibility.lavaAsWater()) return FogType.WATER;
        if (Visibility.hidesLavaFog()) return FogType.NONE;
        return type;
    }
}
