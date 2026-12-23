package adm.mixin;

import adm.features.clutter.Clutter;
import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.Hud;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Hud.class)
public class HudOverlayMixin {

    @WrapWithCondition(
        method = "extractRenderState",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/Hud;extractEffects(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/client/DeltaTracker;)V")
    )
    private boolean adm$effectsHud(Hud self, GuiGraphicsExtractor graphics, DeltaTracker delta) {
        return Clutter.drawsEffectHud();
    }

    @WrapWithCondition(
        method = "extractCameraOverlays",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/Hud;extractVignette(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/world/entity/Entity;)V")
    )
    private boolean adm$vignette(Hud self, GuiGraphicsExtractor graphics, Entity camera) {
        return Clutter.drawsVignette();
    }

    @Inject(method = "extractPortalOverlay", at = @At("HEAD"), cancellable = true)
    private void adm$portalOverlay(GuiGraphicsExtractor graphics, float alpha, CallbackInfo ci) {
        if (Clutter.hidesPortalOverlay()) ci.cancel();
    }
}
