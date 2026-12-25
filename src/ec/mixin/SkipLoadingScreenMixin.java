package com.engineerclient.mixin;

import com.engineerclient.render.Visibility;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.LevelLoadingScreen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.player.LocalPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// Clean Loading Screen: close "Loading terrain" on open. screen only displays; ClientPacketListener.tick tracks/reports load regardless
@Mixin(ClientPacketListener.class)
public abstract class SkipLoadingScreenMixin {
    @Inject(method = "startWaitingForNewLevel", at = @At("TAIL"))
    private void ec$skipLoadingScreen(LocalPlayer player, ClientLevel level, LevelLoadingScreen.Reason reason, CallbackInfo ci) {
        if (!Visibility.closesLoadingScreenEarly()) return;
        if (Minecraft.getInstance().gui.screen() instanceof LevelLoadingScreen screen) screen.onClose();
    }
}
