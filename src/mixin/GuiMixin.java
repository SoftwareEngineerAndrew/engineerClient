package com.engineerclient.mixin;
import com.adm.clickgui.ClickGUI; import com.engineerclient.gui.AdmClickGui; import com.engineerclient.hud.HudEditor; import com.engineerclient.pov.*; import com.engineerclient.render.Visibility;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue; import net.minecraft.client.DeltaTracker; import net.minecraft.client.gui.*; import net.minecraft.client.gui.screens.Screen;
import org.spongepowered.asm.mixin.Mixin; import org.spongepowered.asm.mixin.injection.*; import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
@Mixin(Gui.class)
public class GuiMixin {
@ModifyVariable(method = "setScreen", at = @At("HEAD"), argsOnly = true) private Screen ec$admClickGui(Screen screen) { return screen instanceof ClickGUI ? AdmClickGui.INSTANCE : screen; }
@ModifyVariable(method = "setScreen", at = @At("HEAD"), argsOnly = true) private Screen ec$hudEditor(Screen screen) { return HudEditor.replace(screen); }
@Inject(method = "extractRenderState(Lnet/minecraft/client/DeltaTracker;ZZ)V", at = @At("HEAD")) private void ec$openBlurWindow(DeltaTracker deltaTracker, boolean renderLevel, boolean renderGui, CallbackInfo ci) { Visibility.INSTANCE.setBuildingGui(true); }
@Inject(method = "extractRenderState(Lnet/minecraft/client/DeltaTracker;ZZ)V", at = @At("RETURN"))
private void ec$closeBlurWindow(DeltaTracker deltaTracker, boolean renderLevel, boolean renderGui, CallbackInfo ci) { Visibility.INSTANCE.setBuildingGui(false); }
@ModifyExpressionValue(method = "extractRenderState(Lnet/minecraft/client/DeltaTracker;ZZ)V", require = 0, at = @At(value = "NEW", target = "(Lnet/minecraft/client/Minecraft;Lnet/minecraft/client/renderer/state/gui/GuiRenderState;II)Lnet/minecraft/client/gui/GuiGraphicsExtractor;"))
private GuiGraphicsExtractor dc$posePovUnderGui(GuiGraphicsExtractor gfx) { PoseShare.INSTANCE.frameSafely(); PosePov.INSTANCE.drawUnderGui(gfx); return gfx; }
}
