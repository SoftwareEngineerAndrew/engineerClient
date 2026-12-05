package com.devgineerclient.mixin;

import com.devgineerclient.recorder.EntityCapture;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.PositionPath;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Optional;

// Dungeon Recorder: every moveOrInterpolateTo (other overloads funnel here; snap vs lerp is entity's choice). snapTo/setPos -> EntitySnapTapMixin.
// Hot (1000s/s): plain-flag early return when off.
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
        // Recorder must never break the game.
        try {
            // 26.3: one overload (nullable path + rotation flag) vs three Optionals.
            EntityCapture.onMove((Entity) (Object) this, Optional.ofNullable(pos == null ? null : pos.endPosition()),
                hasRotation ? Optional.of(yRot) : Optional.empty(), hasRotation ? Optional.of(xRot) : Optional.empty());
        } catch (Throwable ignored) {
        }
    }
}
