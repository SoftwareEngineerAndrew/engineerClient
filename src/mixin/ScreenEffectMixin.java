package adm.mixin;

import adm.features.clutter.Clutter;
import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.ScreenEffectRenderer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.state.level.PlayerRenderState;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.resources.Identifier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ScreenEffectRenderer.class)
public class ScreenEffectMixin {

    @WrapWithCondition(
        method = "submit",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/ScreenEffectRenderer;submitWater(Lnet/minecraft/client/renderer/state/level/PlayerRenderState$WaterOverlay;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;)V")
    )
    private boolean adm$waterOverlay(PlayerRenderState.WaterOverlay overlay, PoseStack pose, SubmitNodeCollector collector) {
        return Clutter.drawsWaterOverlay();
    }

    @WrapWithCondition(
        method = "submit",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/ScreenEffectRenderer;submitBlockSprite(Lnet/minecraft/resources/Identifier;FFFFLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;I)V")
    )
    private boolean adm$suffocationOverlay(Identifier atlas, float u0, float v0, float u1, float v1, PoseStack pose, SubmitNodeCollector collector, int color) {
        return Clutter.drawsInWallOverlay();
    }

    @Inject(method = "submitFire", at = @At("HEAD"), cancellable = true)
    private static void adm$fireOverlay(PoseStack pose, SubmitNodeCollector collector, TextureAtlasSprite sprite, CallbackInfo ci) {
        if (Clutter.hidesFireOverlay()) ci.cancel();
    }
}
