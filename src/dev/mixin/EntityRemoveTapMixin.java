package com.devgineerclient.mixin;

import com.devgineerclient.recorder.EntityCapture;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// Written while the entity can still be looked up; Fabric's unload event after it is the same removal.
@Mixin(ClientLevel.class)
public class EntityRemoveTapMixin {

    @Inject(
        method = "removeEntity(ILnet/minecraft/world/entity/Entity$RemovalReason;)V",
        at = @At("HEAD"),
        require = 0,
        expect = 0
    )
    private void dc$recRemove(int id, Entity.RemovalReason reason, CallbackInfo ci) {
        // The recorder must never break the game: whatever it hits stays here.
        try {
            EntityCapture.onLevelRemove((ClientLevel) (Object) this, id, reason);
        } catch (Throwable ignored) {
        }
    }
}
