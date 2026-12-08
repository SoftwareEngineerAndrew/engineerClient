package com.engineerclient.mixin;
import com.engineerclient.render.Visibility; import net.minecraft.client.gui.GuiGraphicsExtractor; import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen; import org.spongepowered.asm.mixin.Mixin; import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
@Mixin(Screen.class)
public class ScreenMixin {
@Inject(method = "extractTransparentBackground", at = @At("HEAD"), cancellable = true)
private void ec$noTint(GuiGraphicsExtractor graphics, CallbackInfo ci) { if ((Object) this instanceof AbstractContainerScreen<?> && Visibility.hidesContainerBackground()) ci.cancel(); }
@Inject(method = "extractBlurredBackground", at = @At("HEAD"), cancellable = true) private void ec$skipVanillaBlurMarker(GuiGraphicsExtractor extractor, CallbackInfo ci) { if (Visibility.INSTANCE.blursGui()) ci.cancel(); } }
