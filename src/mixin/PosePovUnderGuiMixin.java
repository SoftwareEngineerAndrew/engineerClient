package com.engineerclient.mixin;

import com.engineerclient.pov.PosePov;
import com.engineerclient.pov.PoseShare;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Pose POV's feeds go in first, as soon as the frame's GUI is started: the HUD, the screen and every mod's GUI are drawn over
 * them, and peer-to-peer sharing sends this frame's pose (PoseShare.frame). (Here rather than at the HUD call, which is skipped while the HUD is hidden.)
 */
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
