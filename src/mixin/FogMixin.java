package adm.mixin;

import adm.features.clutter.Clutter;
import net.minecraft.client.Camera;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.fog.FogRenderer;
import net.minecraft.world.level.material.FogType;
import org.joml.Vector4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(FogRenderer.class)
public class FogMixin {

    @ModifyVariable(method = "getBuffer", at = @At("HEAD"), argsOnly = true)
    private FogRenderer.FogMode adm$noFog(FogRenderer.FogMode mode) {
        return Clutter.noFog() ? FogRenderer.FogMode.NONE : mode;
    }

    @Inject(method = "computeFogColor", at = @At("TAIL"))
    private void adm$blackSkyFog(
        Camera camera, float partialTick, ClientLevel level, int renderDistance, float darkenAmount, Vector4f dest, CallbackInfo ci
    ) {
        if (Clutter.blackSky() && camera.getFluidInCamera() == FogType.NONE) {
            dest.set(0f, 0f, 0f, 1f);
        }
    }
}
