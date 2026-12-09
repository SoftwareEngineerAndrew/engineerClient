package com.adm.mixin.mixins;

import com.adm.events.ParticleEvent;
import com.adm.events.core.EventBus;
import com.engineerclient.performance.HookStats;
import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.particles.ParticleOptions;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

// Particle spawn gate (Particle Culling's spawn cull + ParticleEvent cancels). Zero-alloc: wraps the private doAddParticle call
// in its 4 public callers (each returns right after it, so skipping the call == the old cancel at doAddParticle HEAD; the
// old cancellable HEAD inject built a CallbackInfo per particle) and posts one reused ParticleEvent (ParticleEvent.acquire).
// Pinned by HookWaveTest (targets/descriptors against 26.3 bytecode).
@Mixin(ClientLevel.class)
public class ClientLevelMixin {

    @WrapWithCondition(
        method = {
            "addParticle(Lnet/minecraft/core/particles/ParticleOptions;DDDDDD)V",
            "addParticle(Lnet/minecraft/core/particles/ParticleOptions;ZZDDDDDD)V",
            "addAlwaysVisibleParticle(Lnet/minecraft/core/particles/ParticleOptions;DDDDDD)V",
            "addAlwaysVisibleParticle(Lnet/minecraft/core/particles/ParticleOptions;ZDDDDDD)V"
        },
        at = @At(value = "INVOKE", target = "Lnet/minecraft/client/multiplayer/ClientLevel;doAddParticle(Lnet/minecraft/core/particles/ParticleOptions;ZZDDDDDD)V"),
        require = 4
    )
    private boolean adm$allowParticle(ClientLevel level, ParticleOptions particle, boolean overrideLimiter, boolean alwaysShowParticles,
                                      double x, double y, double z, double xd, double yd, double zd) {
        HookStats.particleGateCalls++;
        // listeners see every particle the server asked for, then the (legacy) spawn cull decides
        if (EventBus.hasListeners(ParticleEvent.class)) {
            ParticleEvent event = ParticleEvent.acquire(particle, overrideLimiter, alwaysShowParticles, x, y, z, xd, yd, zd);
            try {
                if (event.postAndCatch()) return false;
            } finally {
                ParticleEvent.release(event);
            }
        }
        return !com.engineerclient.culling.ParticleCulling.cullsSpawn(x, y, z);
    }
}
