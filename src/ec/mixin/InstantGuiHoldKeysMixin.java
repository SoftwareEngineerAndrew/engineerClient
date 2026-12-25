package com.engineerclient.mixin;

import com.engineerclient.terminals.InstantGui;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.screens.Screen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

// Terminals > Open GUI Instantly > Hold Keys Until Server Opens: the blank terminal screen does not release held keys; Hypixel's own
// window does, at the moment vanilla would. Only that one call is skipped, only for that screen (setScreen's only releaseAll call, javap).
@Mixin(Gui.class)
public class InstantGuiHoldKeysMixin {
    @WrapOperation(method = "setScreen", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/KeyMapping;releaseAll()V"))
    private void ec$holdKeysForInstantGui(Operation<Void> original, @Local(argsOnly = true) Screen screen) {
        if (InstantGui.holdsKeys(screen)) {
            return;
        }
        original.call();
    }
}
