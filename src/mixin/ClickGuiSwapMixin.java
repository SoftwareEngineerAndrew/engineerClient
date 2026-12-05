package com.engineerclient.mixin;

import com.engineerclient.gui.AdmClickGui;
import com.adm.clickgui.ClickGUI;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.screens.Screen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

// Every route into ADM Click GUI (keybind, /od, Mod Menu) opens ours.
@Mixin(Gui.class)
public class ClickGuiSwapMixin {
    @ModifyVariable(method = "setScreen", at = @At("HEAD"), argsOnly = true)
    private Screen ec$admClickGui(Screen screen) {
        return screen instanceof ClickGUI ? AdmClickGui.INSTANCE : screen;
    }
}
