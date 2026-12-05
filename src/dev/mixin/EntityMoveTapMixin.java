package com.devgineerclient.mixin;

import com.devgineerclient.recorder.EntityCapture;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.PositionPath;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Optional;

// The other three overloads end up here; snapTo/setPos moves are EntitySnapTapMixin's.
// Fires thousands of times a second, so it returns on a plain flag when the recorder is off.
@Mixin(Entity.class)
public class EntityMoveTapMixin {

    @Inject(
        method = "moveOrInterpolateTo(Lnet/minecraft/world/entity/PositionPath;FFZ)V",
        at = @At("HEAD"),
        require = 0,
        expect = 0
    )
    private void dc$recMove(PositionPath pos, float yRot, float xRot, boolean hasRotation, CallbackInfo ci) {
        if (!EntityCapture.movesOn) return;
        // The recorder must never break the game: whatever it hits stays here.
        try {
            // 26.3: one overload, a nullable path and a rotation flag instead of three Optionals.
            EntityCapture.onMove((Entity) (Object) this, Optional.ofNullable(pos == null ? null : pos.endPosition()),
                hasRotation ? Optional.of(yRot) : Optional.empty(), hasRotation ? Optional.of(xRot) : Optional.empty());
        } catch (Throwable ignored) {
        }
    }
}
