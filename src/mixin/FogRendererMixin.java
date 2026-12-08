package com.engineerclient.mixin;
import com.engineerclient.render.Visibility; import com.llamalad7.mixinextras.injector.ModifyReturnValue; import net.minecraft.client.Camera; import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.fog.FogRenderer; import net.minecraft.world.level.material.FogType; import org.joml.Vector4f; import org.spongepowered.asm.mixin.Mixin; import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
@Mixin(FogRenderer.class)
public class FogRendererMixin {
@Inject(method = "computeFogColor", at = @At("TAIL")) private void ec$blackSky(Camera camera, float partialTick, ClientLevel level, int renderDistance, float darkenAmount, Vector4f dest, CallbackInfo ci) {
if (Visibility.INSTANCE.blackSkyActive() && camera.getFluidInCamera() == FogType.NONE) dest.set(0f, 0f, 0f, 1f);
}
@ModifyReturnValue(method = "getFogType", at = @At("RETURN")) private FogType ec$lavaAsWater(FogType type) { return type == FogType.LAVA && Visibility.lavaAsWater() ? FogType.WATER : type; }
@ModifyVariable(method = "getBuffer", at = @At("HEAD"), argsOnly = true) private FogRenderer.FogMode ec$noFog(FogRenderer.FogMode mode) { return Visibility.INSTANCE.noFog() ? FogRenderer.FogMode.NONE : mode; } }
