package com.engineerclient.mixin;

import com.engineerclient.misc.Zpew;
import com.adm.features.impl.render.Etherwarp;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

// From the camera, not the player the server hasn't moved yet, so it shows where the next etherwarp lands.
// getEtherPos adds the eye height itself.
@Mixin(value = Etherwarp.class, remap = false)
public abstract class ZpewEtherwarpOverlayMixin {

    @ModifyVariable(method = "getEtherPos", at = @At("HEAD"), argsOnly = true)
    private Vec3 ec$zpewEtherFrom(Vec3 position) {
        try {
            Vec3 camera = Zpew.cameraPos();
            return camera != null ? camera : position;
        } catch (Throwable ignored) {
            return position;
        }
    }
}
