package com.engineerclient.mixin;

import adm.ec.events.ParticleEvent;
import adm.ec.events.core.EventBus;
import adm.ec.events.core.PostGuard;
import com.engineerclient.render.Visibility;
import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.protocol.game.ClientboundLevelParticlesPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientPacketListener.class)
public class ParticlePacketMixin {

    @Inject(method = "handleParticleEvent", at = @At("HEAD"), cancellable = true)
    private void ec$onParticlePacket(ClientboundLevelParticlesPacket packet, CallbackInfo ci) {
        if (!Minecraft.getInstance().isSameThread() || !PostGuard.wants(ParticleEvent.class)) return;
        ParticleOptions options = packet.particle();
        Identifier key = BuiltInRegistries.PARTICLE_TYPE.getKey(options.getType());
        if (key == null) return;
        ParticleEvent event = new ParticleEvent(
            key.toString(),
            new Vec3(packet.x(), packet.y(), packet.z()),
            options,
            packet.overrideLimiter(),
            packet.alwaysShow()
        );
        if (EventBus.INSTANCE.postAndCatch(event)) {
            ci.cancel();
        }
    }

    @WrapWithCondition(
        method = "handleExplosion",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/client/multiplayer/ClientLevel;addParticle(Lnet/minecraft/core/particles/ParticleOptions;DDDDDD)V"
        )
    )
    private boolean ec$hideExplosionParticle(
        ClientLevel level, ParticleOptions options, double x, double y, double z, double xd, double yd, double zd
    ) {
        if (Visibility.hidesExplosion(options)) return false;
        if (PostGuard.wants(ParticleEvent.class)) {
            Identifier key = BuiltInRegistries.PARTICLE_TYPE.getKey(options.getType());
            if (key != null) {
                ParticleEvent event = new ParticleEvent(key.toString(), new Vec3(x, y, z), options, false, false);
                if (EventBus.INSTANCE.postAndCatch(event)) return false;
            }
        }
        return true;
    }
}
