package com.devgineerclient.mixin;

import com.devgineerclient.recorder.EffectsCapture;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleEngine;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// Every particle + tracking emitter (crit/enchant bursts following an entity). add() = sole entry (level, block break, mods); ctor done -> pos/motion/lifetime set.
@Mixin(ParticleEngine.class)
public abstract class ParticleEngineTapMixin {

    @Inject(method = "add(Lnet/minecraft/client/particle/Particle;)V", at = @At("HEAD"), require = 0, expect = 0)
    private void dc$particleSpawned(Particle particle, CallbackInfo ci) {
        try {
            EffectsCapture.spawned(particle);
        } catch (Throwable ignored) {
        }
    }

    @Inject(
        method = "createTrackingEmitter(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/core/particles/ParticleOptions;)V",
        at = @At("HEAD"),
        require = 0,
        expect = 0
    )
    private void dc$emitter(Entity entity, ParticleOptions options, CallbackInfo ci) {
        try {
            EffectsCapture.emitter(entity, options, -1);
        } catch (Throwable ignored) {
        }
    }

    @Inject(
        method = "createTrackingEmitter(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/core/particles/ParticleOptions;I)V",
        at = @At("HEAD"),
        require = 0,
        expect = 0
    )
    private void dc$emitterFor(Entity entity, ParticleOptions options, int lifetime, CallbackInfo ci) {
        try {
            EffectsCapture.emitter(entity, options, lifetime);
        } catch (Throwable ignored) {
        }
    }
}
