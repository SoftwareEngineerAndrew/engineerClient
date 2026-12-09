package com.engineerclient.mixin.sodium;

import com.engineerclient.culling.EntityCulling;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

// Entity Culling's keep rules (starred, teammates, highlighted) over Sodium's entity cull inside rooms Chunk Culling pruned.
@Pseudo
@Mixin(targets = "net.caffeinemc.mods.sodium.client.render.SodiumWorldRenderer", remap = false)
public class SodiumEntityVisibleMixin {
    @ModifyReturnValue(method = "isEntityVisible", at = @At("RETURN"), remap = false, require = 0)
    private boolean ec$keepInHiddenRoom(boolean visible, @Local(argsOnly = true) Entity entity) {
        return visible || EntityCulling.keepsInHiddenRoom(entity);
    }
}
