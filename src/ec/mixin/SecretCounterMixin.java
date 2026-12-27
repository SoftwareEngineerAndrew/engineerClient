package com.engineerclient.mixin;

import com.engineerclient.dungeon.SecretCounter;
import net.minecraft.client.gui.Hud;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

@Mixin(value = Hud.class, priority = 900)
public class SecretCounterMixin {
    // action bar packet and chat-to-action-bar both end here; Fabric message events only see the latter
    @ModifyVariable(method = "setOverlayMessage", at = @At("HEAD"), argsOnly = true)
    private Component ec$secretCounter(Component message) {
        if (message == null) return null;
        return SecretCounter.overlay(message);
    }
}
