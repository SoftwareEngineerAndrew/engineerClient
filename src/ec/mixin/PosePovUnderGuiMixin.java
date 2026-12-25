package com.engineerclient.mixin;

import com.engineerclient.pov.PosePov;
import com.engineerclient.pov.PoseShare;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

// Pose POV feeds drawn first at GUI start (HUD/screens/mods over them); PoseShare.frame sends this frame's pose.
// Here, not at HUD call: that's skipped while HUD hidden.
@Mixin(Gui.class)
public class PosePovUnderGuiMixin {
    @ModifyExpressionValue(
        method = "extractRenderState(Lnet/minecraft/client/DeltaTracker;ZZ)V",
        require = 0,
        at = @At(value = "NEW", target = "(Lnet/minecraft/client/Minecraft;Lnet/minecraft/client/renderer/state/gui/GuiRenderState;II)Lnet/minecraft/client/gui/GuiGraphicsExtractor;")
    )
    private GuiGraphicsExtractor dc$posePovUnderGui(GuiGraphicsExtractor gfx) {
        PoseShare.INSTANCE.frameSafely();
        PosePov.INSTANCE.drawUnderGui(gfx);
        return gfx;
    }
}
