package com.engineerclient.mixin;

import com.engineerclient.terminals.TermOpenGuard;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.MultiPlayerGameMode;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(Minecraft.class)
public class TerminalClickGuardMixin {
    @Shadow public int missTime;
    @Shadow @Nullable public HitResult hitResult;
    @Shadow @Nullable public LocalPlayer player;
    @Shadow @Nullable public MultiPlayerGameMode gameMode;
    @Shadow @Nullable public ClientLevel level;

    @Inject(method = "startAttack", at = @At("HEAD"), cancellable = true)
    private void ec$guardTerminalAttack(CallbackInfoReturnable<Boolean> cir) {
        if (missTime > 0 || player == null || player.isHandsBusy() || gameMode == null || gameMode.isSpectator()) return;
        if (hitResult instanceof EntityHitResult ehr && TermOpenGuard.handleEntityClick(ehr.getEntity())) {
            cir.setReturnValue(false);
        }
    }

    @Inject(method = "startUseItem", at = @At("HEAD"), cancellable = true)
    private void ec$guardTerminalUse(CallbackInfo ci) {
        if (gameMode == null || gameMode.isDestroying() || player == null || player.isHandsBusy() || level == null) return;
        if (!(hitResult instanceof EntityHitResult ehr)) return;
        Entity entity = ehr.getEntity();
        if (!level.getWorldBorder().isWithinBounds(entity.blockPosition())) return;
        if (!player.isWithinEntityInteractionRange(entity, 0.0)) return;
        if (TermOpenGuard.handleEntityClick(entity)) {
            ci.cancel();
        }
    }
}
