package com.engineerclient.mixin.core;

import com.engineerclient.hud.HudEditor;
import com.engineerclient.misc.OnScreen;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;

// ADM HUDs never off-screen in play: render(example=false) = play; true = HUD editor, clamps itself
@Pseudo
@Mixin(targets = "com.adm.clickgui.HudLayer", remap = false)
public class HudOnScreenMixin {
    @WrapMethod(method = "render", remap = false)
    private void ec$hudsOnScreen(GuiGraphicsExtractor graphics, boolean example, int mouseX, int mouseY, Operation<Void> original) {
        if (example) {
            original.call(graphics, example, mouseX, mouseY);
            return;
        }
        if (HudEditor.isOpen()) return;
        OnScreen.hudsOnScreen(() -> original.call(graphics, example, mouseX, mouseY));
    }
}
