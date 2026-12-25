package com.engineerclient.mixin;

import com.engineerclient.skyblock.PingMenus;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(AbstractContainerScreen.class)
public class PingMenusScreenCloseMixin {
    @Inject(method = "onClose", at = @At("HEAD"), cancellable = true)
    private void ec$holdScreenClose(CallbackInfo ci) {
        if (PingMenus.shouldHoldScreenClose((AbstractContainerScreen<?>) (Object) this)) {
            ci.cancel();
        }
    }

    @Inject(method = "extractRenderState", at = @At("HEAD"), cancellable = true)
    private void ec$hideEmptyInitialLoad(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick, CallbackInfo ci) {
        if (PingMenus.shouldHideEmptyRender((AbstractContainerScreen<?>) (Object) this)) {
            ci.cancel();
        }
    }
}
